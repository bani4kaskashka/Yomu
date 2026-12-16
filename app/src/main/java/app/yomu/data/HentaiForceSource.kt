package app.yomu.data

import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * HentaiForce (https://hentaiforce.net), read from its plain HTML pages.
 * A gallery id is the number in /view/<id>. The list cursor is the address of the next page, as the site links it.
 */
class HentaiForceSource : Source {
    override val id = "hf"
    override val name = "HentaiForce"
    private val host = "hentaiforce.net"
    private val base = "https://hentaiforce.net"

    override val sorts = listOf(
        SortOption("date", "Newest"),
        SortOption("popular", "Popular"),
    )
    override val languages = listOf("english", "japanese")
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
        val popular = spec.sort == "popular"
        val text = spec.text.trim()
        val include = (spec.include + listOfNotNull(spec.language.takeIf { it.isNotEmpty() }?.let { Tag("language", it) })).distinct()
        if (text.isEmpty() && spec.exclude.isEmpty()) {
            if (include.isEmpty() && !popular) return "$base/"
            // One tag alone has its own listing page.
            val path = include.singleOrNull()?.let { listingPath(it) }
            if (path != null) return base + path + (if (popular) "/popular" else "")
        }
        val parts = ArrayList<String>()
        if (text.isNotEmpty()) parts += text
        include.forEach { parts += term(it) }
        spec.exclude.forEach { parts += "-" + term(it) }
        // The search wants something to look for; this matches every gallery.
        if (parts.all { it.startsWith("-") }) parts.add(0, "pages:>0")
        val b = "$base/search".toHttpUrl().newBuilder().addQueryParameter("q", parts.joinToString(" "))
        if (popular) b.addQueryParameter("sort", "popular")
        return b.build().toString()
    }

    private fun quote(s: String) = "\"" + s.replace('"', ' ').trim() + "\""

    /** A search term. Only tag:, language: and category: are field names here; artists, parodies and so on are searched as text. */
    private fun term(t: Tag): String = when (t.ns) {
        "tag" -> "tag:" + quote(t.name)
        "language" -> "language:" + quote(t.name)
        "category" -> "category:" + quote(t.name)
        else -> quote(t.name)
    }

    private fun listingPath(t: Tag): String? {
        paths[t]?.let { return it }
        val dir = when (t.ns) {
            "tag", "artist", "parody", "character", "language", "category" -> t.ns
            else -> return null
        }
        val s = slug(t.name)
        return if (s.isEmpty()) null else "/$dir/$s"
    }

    /** "ahegao (female)" is /tag/ahegao-female on the site. */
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
        val out = LinkedHashMap<String, Gallery>()
        for (d in doc.select("div.gallery")) {
            // The front page also has parody tiles in the same markup; only /view/ links are galleries.
            val a = d.selectFirst("a.gallery-thumb[href*=/view/]") ?: continue
            val gid = Regex("/view/(\\d+)").find(a.attr("href"))?.groupValues?.get(1) ?: continue
            out.putIfAbsent(
                gid,
                Gallery(
                    sourceId = id,
                    id = gid,
                    title = d.selectFirst(".gallery-name a")?.text().orEmpty(),
                    thumb = imgUrl(a.selectFirst("img[data-src]") ?: a.selectFirst("img")),
                    category = d.selectFirst(".gallery-type a")?.text().orEmpty(),
                ),
            )
        }
        return out.values.toList()
    }

    /** The tag behind a link like /tag/full-color; the link text also holds a counter badge, which is left out. */
    private fun tagOf(a: Element): Tag? {
        val name = a.ownText().trim().lowercase()
        if (name.isEmpty()) return null
        val url = a.absUrl("href").toHttpUrlOrNull() ?: return Tag("", name)
        val seg = url.pathSegments
        val ns = if (url.host != host || seg.size != 2 || seg[1].isEmpty()) "" else when (seg[0]) {
            "tag", "artist", "parody", "character", "group", "language", "category" -> seg[0]
            else -> ""
        }
        val tag = Tag(ns, name)
        if (ns.isNotEmpty()) paths[tag] = url.encodedPath
        return tag
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/view/${g.id}"), base)
        val tags = ArrayList<Tag>()
        val info = ArrayList<Pair<String, String>>()
        for (c in doc.select("#gallery-main-info div.tag-container")) {
            val links = c.select("a.tag-btn[href]")
            if (links.isEmpty()) {
                // Plain rows such as "Pages: 201" and "Posted: 4 weeks ago".
                val t = c.text().trim()
                val i = t.indexOf(':')
                if (i > 0 && i < t.length - 1) info += t.substring(0, i).trim() to t.substring(i + 1).trim()
            } else {
                for (a in links) {
                    val t = tagOf(a) ?: continue
                    if (t !in tags) tags += t
                }
            }
        }
        val declared = info.firstOrNull { it.first == "Pages" }?.second?.toIntOrNull() ?: 0
        val cover = imgUrl(doc.selectFirst("#gallery-main-cover img"))

        // The page shows only the first ten thumbnails (the rest needs the site's own script and session),
        // but they are plainly numbered: <media>-1t.jpg, <media>-2t.jpg, ...
        val seen = HashMap<Int, Thumb>()
        for (a in doc.select("#gallery-pages div.single-thumb a[href]")) {
            val n = a.attr("href").trimEnd('/').substringAfterLast('/').toIntOrNull() ?: continue
            val img = a.selectFirst("img[data-src]") ?: a.selectFirst("img") ?: continue
            val th = imgUrl(img)
            if (th.isEmpty()) continue
            seen[n] = Thumb(th, w = img.attr("width").toIntOrNull() ?: 0, h = img.attr("height").toIntOrNull() ?: 0)
        }
        val m = seen.values.firstNotNullOfOrNull { Regex("^(.*-)\\d+t\\.(\\w+)$").find(it.url) }
        val prefix = m?.groupValues?.get(1)
            ?: if (cover.contains("-cover.")) cover.substringBeforeLast("-cover.") + "-" else ""
        val ext = m?.groupValues?.get(2) ?: "jpg"
        val count = maxOf(declared, seen.keys.maxOrNull() ?: 0)
        val pages = (0 until count).map { i ->
            val known = seen[i + 1]
            val thumb = known ?: if (prefix.isNotEmpty()) Thumb("$prefix${i + 1}t.$ext") else null
            PageRef(i, thumb?.url.orEmpty(), thumb, known?.ratio ?: 0f)
        }

        if (info.none { it.first == "Pages" }) info.add(0, "Pages" to pages.size.toString())
        val gallery = g.copy(
            title = doc.selectFirst("#gallery-main-info h1")?.text().orEmpty().ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { cover },
            category = tags.firstOrNull { it.ns == "category" }?.name.orEmpty().ifEmpty { g.category },
            language = tags.firstOrNull { it.ns == "language" && it.name != "translated" && it.name != "rewrite" }?.name.orEmpty(),
            pages = pages.size,
            posted = info.firstOrNull { it.first == "Posted" }?.second.orEmpty(),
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
        // The picture sits next to its thumbnail: <media>-12t.jpg -> <media>-12.jpg.
        val guess = page.ref.replace(Regex("(\\d)t\\.(\\w+)$"), "\$1.\$2")
        if (attempt == 0 && guess != page.ref) return guess
        // Thumbnails are always jpg but the picture can be a png, gif or webp: the reader page has the real address.
        val doc = Jsoup.parse(Net.get("$base/view/${g.id}/${page.index + 1}"), base)
        val src = imgUrl(doc.selectFirst("img.js-main-img"))
        if (src.isEmpty()) throw SourceException("HentaiForce did not show this page.")
        return src
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.substringAfter(':').trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val letter = when (q[0]) {
            in 'a'..'z' -> q[0].toString()
            in '0'..'9' -> "0-9"
            else -> return emptyList()
        }
        val tags = letters[letter] ?: loadLetter(letter).also { if (it.isNotEmpty()) letters[letter] = it }
        return (tags.filter { it.name.startsWith(q) } + tags.filter { !it.name.startsWith(q) && it.name.contains(q) }).take(15)
    }

    /** The site has no autocomplete, only a tag index per first letter, about fifty tags to a page. */
    private suspend fun loadLetter(letter: String): List<Tag> {
        val out = LinkedHashSet<Tag>()
        var url: String? = "$base/tags-$letter"
        var fetched = 0
        try {
            while (url != null && fetched < 5) {
                if (fetched > 0) delay(300)
                val doc = Jsoup.parse(Net.get(url), base)
                fetched++
                for (a in doc.select("div.tag-listing a.tag-btn[href]")) {
                    val t = tagOf(a) ?: continue
                    if (t.ns.isNotEmpty()) out += t
                }
                url = doc.selectFirst("ul.pagination a[rel=next]")?.absUrl("href")
                    ?.takeIf { it.toHttpUrlOrNull()?.host == host }
            }
        } catch (_: SourceException) {
            // Suggestions are optional; keep the pages that did load.
        }
        return out.toList()
    }

    override fun webUrl(g: Gallery) = "$base/view/${g.id}"
}
