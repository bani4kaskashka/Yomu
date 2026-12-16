package app.yomu.data

import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * 3Hentai (https://3hentai.net), read from its plain HTML pages.
 * A gallery id is the number in /d/<id>. The list cursor is the address of the next page, as the site links it.
 */
class ThreeHentaiSource : Source {
    override val id = "3h"
    override val name = "3Hentai"
    private val host = "3hentai.net"
    private val base = "https://3hentai.net"

    override val sorts = listOf(
        SortOption("date", "Newest"),
        SortOption("popular-24h", "Popular today"),
        SortOption("popular-7d", "Popular this week"),
        SortOption("popular", "Popular all time"),
    )
    override val languages = listOf("english", "japanese", "chinese")
    override val supportsExclude = true

    /** Listing pages the site itself linked for a tag, so opening a tag goes to exactly that page. */
    private val paths = ConcurrentHashMap<Tag, String>()

    /** Tag index pages already loaded for suggestions, by first letter. */
    private val letters = ConcurrentHashMap<String, List<Tag>>()

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val url = cursor?.takeIf { it.toHttpUrlOrNull()?.host == host } ?: firstUrl(spec)
        val doc = Jsoup.parse(Net.get(url), base)
        val items = parseList(doc)
        val next = doc.selectFirst("ul.pagination a[rel=next]")?.absUrl("href").orEmpty()
        return ListPage(items, next.takeIf { it.isNotEmpty() && items.isNotEmpty() })
    }

    private fun firstUrl(spec: SearchSpec): String {
        val sort = spec.sort.takeIf { s -> sorts.any { it.id == s } } ?: "date"
        val text = spec.text.trim()
        val include = (spec.include + listOfNotNull(spec.language.takeIf { it.isNotEmpty() }?.let { Tag("language", it) })).distinct()
        if (text.isEmpty() && spec.exclude.isEmpty()) {
            if (include.isEmpty() && sort == "date") return "$base/"
            // One tag alone has its own listing page.
            val path = include.singleOrNull()?.let { listingPath(it) }
            if (path != null) return base + path + (if (sort == "date") "" else "?sort=$sort")
        }
        val parts = ArrayList<String>()
        if (text.isNotEmpty()) parts += text
        include.forEach { parts += term(it) }
        spec.exclude.forEach { parts += "-" + term(it) }
        // The search wants something to look for; this matches every gallery.
        if (parts.all { it.startsWith("-") }) parts.add(0, "pages:>0")
        val b = "$base/search".toHttpUrl().newBuilder().addQueryParameter("q", parts.joinToString(" "))
        if (sort != "date") b.addQueryParameter("sort", sort)
        return b.build().toString()
    }

    private fun quote(s: String) = "\"" + s.replace('"', ' ').trim() + "\""

    /** A search term. Only tag:, language: and category: (and series:) are known field names; the rest is searched as text. */
    private fun term(t: Tag): String = when (t.ns) {
        "tag", "artist" -> "tag:" + quote(t.name)
        "parody", "series" -> "series:" + quote(t.name)
        "language" -> "language:" + quote(t.name)
        "category" -> "category:" + quote(t.name)
        else -> quote(t.name)
    }

    private fun listingPath(t: Tag): String? {
        paths[t]?.let { return it }
        val dir = when (t.ns) {
            "tag", "artist" -> "tags"
            "parody", "series" -> "series"
            "character" -> "characters"
            "group" -> "groups"
            "language" -> "language"
            "category" -> "category"
            else -> return null
        }
        val s = slug(t.name)
        return if (s.isEmpty()) null else "/$dir/$s"
    }

    /** "anal (male)" is /tags/anal-male on the site. */
    private fun slug(name: String): String =
        name.trim().lowercase().replace(Regex("[^a-z0-9\\s_-]"), "").replace(Regex("[\\s_-]+"), "-").trim('-')

    private fun abs(src: String) = when {
        src.isEmpty() -> ""
        src.startsWith("https://") -> src
        src.startsWith("http://") -> "https://" + src.removePrefix("http://")
        src.startsWith("//") -> "https:$src"
        src.startsWith("/") -> base + src
        else -> "$base/$src"
    }

    private fun imgUrl(img: Element?): String =
        if (img == null) "" else abs(img.attr("data-src").ifEmpty { img.attr("src") })

    private fun parseList(doc: Document): List<Gallery> {
        // The front page shows a strip of popular galleries above the newest uploads; the listing is the last block.
        val blocks = doc.select("div.listing-container")
        val root: Element = (if (blocks.size > 1) blocks.last() else null) ?: doc
        val out = LinkedHashMap<String, Gallery>()
        for (d in root.select("div.doujin")) {
            val a = d.selectFirst("a.cover[href]") ?: continue
            val gid = Regex("/d/(\\d+)").find(a.attr("href"))?.groupValues?.get(1) ?: continue
            val flag = d.classNames().firstOrNull { it.startsWith("flag-") }.orEmpty().removePrefix("flag-")
            out.putIfAbsent(
                gid,
                Gallery(
                    sourceId = id,
                    id = gid,
                    title = a.selectFirst(".title")?.text().orEmpty(),
                    thumb = imgUrl(a.selectFirst("img[data-src]") ?: a.selectFirst("img")),
                    language = when (flag) {
                        "eng" -> "english"
                        "jpn" -> "japanese"
                        "chi", "chn", "zho", "cn" -> "chinese"
                        "kor" -> "korean"
                        "spa", "esp" -> "spanish"
                        "fra", "fre" -> "french"
                        "deu", "ger" -> "german"
                        "rus" -> "russian"
                        "ita" -> "italian"
                        "por" -> "portuguese"
                        else -> ""
                    },
                    pages = d.selectFirst(".nb-imgs")?.attr("data-nb-imgs")?.toIntOrNull() ?: 0,
                ),
            )
        }
        return out.values.toList()
    }

    /** The tag behind a link like /tags/full-color. Links that are not a listing page give a tag without namespace. */
    private fun tagOf(a: Element): Tag? {
        val name = a.text().trim().lowercase()
        if (name.isEmpty()) return null
        val url = a.absUrl("href").toHttpUrlOrNull() ?: return Tag("", name)
        val seg = url.pathSegments
        val ns = if (url.host != host || seg.size != 2 || seg[1].isEmpty()) "" else when (seg[0]) {
            "tags" -> "tag"
            "series" -> "parody"
            "characters" -> "character"
            "groups" -> "group"
            "artists" -> "artist"
            "language" -> "language"
            "category" -> "category"
            else -> ""
        }
        val tag = Tag(ns, name)
        if (ns.isNotEmpty()) paths[tag] = url.encodedPath
        return tag
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/d/${g.id}"), base)
        val tags = ArrayList<Tag>()
        for (a in doc.select("#main-info div.tag-container a.name[href]")) {
            val t = tagOf(a) ?: continue
            if (t !in tags) tags += t
        }
        val declared = doc.select("#main-info div.tag-container")
            .firstOrNull { it.ownText().trim().startsWith("Pages") }
            ?.selectFirst(".field-light-text")?.text()?.trim()?.toIntOrNull() ?: 0
        val cover = imgUrl(doc.selectFirst("#main-info a.main-cover img"))

        val pages = ArrayList<PageRef>()
        for (a in doc.select("#thumbnail-gallery div.single-thumb a[href]")) {
            // Every thumbnail is there twice: the lazy one and a copy inside <noscript>.
            val img = a.selectFirst("img[data-src]") ?: a.selectFirst("img") ?: continue
            val th = imgUrl(img)
            if (th.isEmpty()) continue
            val w = img.attr("width").toIntOrNull() ?: 0
            val h = img.attr("height").toIntOrNull() ?: 0
            pages += PageRef(pages.size, th, Thumb(th, w = w, h = h), if (w > 0 && h > 0) w.toFloat() / h else 0f)
        }
        if (pages.isEmpty() && declared > 0 && cover.contains('/')) {
            // No thumbnails on the page: they sit next to the cover as 1t.jpg, 2t.jpg, ...
            val dir = cover.substringBeforeLast('/')
            for (i in 0 until declared) {
                val th = "$dir/${i + 1}t.jpg"
                pages += PageRef(i, th, Thumb(th))
            }
        }

        val posted = doc.selectFirst("#main-info time[datetime]")?.attr("datetime")?.take(10).orEmpty()
        val info = ArrayList<Pair<String, String>>()
        info += "Pages" to pages.size.toString()
        if (posted.isNotEmpty()) info += "Uploaded" to posted
        val gallery = g.copy(
            title = doc.selectFirst("#main-info h1")?.text().orEmpty().ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { cover },
            category = tags.firstOrNull { it.ns == "category" }?.name.orEmpty(),
            language = tags.firstOrNull { it.ns == "language" && it.name != "translated" && it.name != "rewrite" }?.name.orEmpty().ifEmpty { g.language },
            pages = pages.size,
            posted = posted,
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            tags = tags,
            pageCount = pages.size,
            chunkSize = pages.size.coerceAtLeast(1),
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        // The picture sits next to its thumbnail: 12t.jpg -> 12.jpg.
        val guess = page.ref.replace(Regex("(\\d)t\\.(\\w+)$"), "\$1.\$2")
        if (attempt == 0 && guess != page.ref) return guess
        // Thumbnails are always jpg but the picture can be a png, gif or webp: the reader page has the real address.
        val doc = Jsoup.parse(Net.get("$base/d/${g.id}/${page.index + 1}"), base)
        val src = imgUrl(doc.selectFirst("img.js-main-img"))
        if (src.isEmpty()) throw SourceException("3Hentai did not show this page.")
        return src
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.substringAfter(':').trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val letter = if (q[0] in 'a'..'z') q[0].toString() else "%23"
        val tags = letters[letter] ?: loadLetter(letter).also { if (it.isNotEmpty()) letters[letter] = it }
        return (tags.filter { it.name.startsWith(q) } + tags.filter { !it.name.startsWith(q) && it.name.contains(q) }).take(15)
    }

    /** The site has no autocomplete, only index pages per first letter (tags, series, characters). */
    private suspend fun loadLetter(letter: String): List<Tag> {
        val out = LinkedHashSet<Tag>()
        for (index in listOf("tags", "series", "characters")) {
            try {
                if (index != "tags") delay(300)
                val doc = Jsoup.parse(Net.get("$base/$index?letter=$letter"), base)
                for (a in doc.select("div.tag-listing-container a.name[href]")) {
                    val t = tagOf(a) ?: continue
                    if (t.ns.isNotEmpty()) out += t
                }
            } catch (_: SourceException) {
                // Suggestions are optional; keep what the other index pages gave.
            }
        }
        return out.toList()
    }

    override fun webUrl(g: Gallery) = "$base/d/${g.id}"
}
