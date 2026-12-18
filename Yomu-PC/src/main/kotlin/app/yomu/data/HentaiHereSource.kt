package app.yomu.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * hentaihere.com, read from its plain HTML. The reader page carries the image list as a JSON block
 * (script data-reader-data).
 *
 * A series has chapters. A gallery id is the series path ("original/123-some-title"), or that path plus a chapter id
 * ("original/123-some-title/4567") for one chapter. A series with a single chapter opens straight into its pages,
 * a series with several is a folder of chapters.
 */
class HentaiHereSource : Source {
    override val id = "hh"
    override val name = "HentaiHere"
    private val base = "https://hentaihere.com"

    override val sorts = listOf(
        SortOption("latest", "Recently updated"),
        SortOption("newest", "Newest"),
        SortOption("most-viewed", "Most read"),
        SortOption("top-rated", "Highest rated"),
        SortOption("most-chapters", "Most chapters"),
        SortOption("most-pages", "Most pages"),
        SortOption("alphabetical", "A to Z"),
        SortOption("oldest", "Oldest"),
        SortOption("best", "Best match"),
    )
    private val typeIds = linkedMapOf("Original" to "original", "Doujinshi" to "doujinshi", "Image set" to "imageset")
    override val categories: List<String> = typeIds.keys.toList()

    /** "namespace:name" -> the site's tag id, learned from the tag list and from every page seen. */
    private val tagIds = ConcurrentHashMap<String, Int>()
    @Volatile private var siteTags: List<Tag> = emptyList()
    @Volatile private var lastSeries: Pair<String, List<Gallery>>? = null

    private val seriesPath = Regex("(original|doujinshi|imageset)/\\d+[^/]*")
    private val tagLink = Regex("/([a-z]+)/(\\d+)-[^/?#]*$")
    private val readerLink = Regex("/reader/[^/]+/(\\d+)")
    private val readerData = Regex("<script\\b[^>]*\\bdata-reader-data[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
    private val newUpload = Regex("/c\\d+-[A-Za-z0-9]+$")

    private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

    /** "/original/123-title?x#y" or the same as a full URL -> "original/123-title". */
    private fun path(u: String): String =
        (if (u.startsWith("http")) u.substringAfter("://").substringAfter('/', "") else u)
            .substringBefore('#').substringBefore('?').trim('/')

    private fun absolute(u: String) = when {
        u.isEmpty() -> ""
        u.startsWith("http") -> u
        u.startsWith("//") -> "https:$u"
        u.startsWith("/") -> base + u
        else -> "$base/$u"
    }

    private fun ns(type: String) = when (type) {
        "", "content", "category", "tag" -> "tag"
        else -> type
    }

    private fun key(t: Tag) = ns(t.ns.trim().lowercase()) + ":" + t.name.trim().lowercase()

    /** A link such as /artist/12-name or /content/34-name as a Tag, remembering its id. */
    private fun tagOf(a: Element): Tag? {
        val m = tagLink.find(a.attr("href").substringBefore('?').substringBefore('#').trimEnd('/')) ?: return null
        val kind = m.groupValues[1]
        if (kind == "browse" || kind == "reader" || kind in typeIds.values) return null
        val name = a.text().trim().lowercase()
        if (name.isEmpty()) return null
        val t = Tag(ns(kind), name)
        m.groupValues[2].toIntOrNull()?.let { tagIds[key(t)] = it }
        return t
    }

    private suspend fun loadTags() {
        if (siteTags.isNotEmpty()) return
        try {
            val body = withContext(Dispatchers.IO) {
                Net.client.newCall(Request.Builder().url("$base/search/tags").header("Accept", "application/json").build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.string().orEmpty() else ""
                }
            }
            val arr = JSONArray(body)
            val tags = ArrayList<Tag>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.str("name").trim().lowercase()
                if (name.isEmpty()) continue
                val t = Tag("tag", name)
                val tid = o.optInt("id")
                if (tid > 0) tagIds[key(t)] = tid
                tags += t
            }
            if (tags.isNotEmpty()) siteTags = tags
        } catch (_: IOException) {
        } catch (_: JSONException) {
        }
    }

    private fun quoted(name: String) = "\"" + name.replace("\"", " ").trim().lowercase() + "\""

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        if (spec.parent.isNotEmpty()) return ListPage(chapters(spec.parent), null)
        val page = cursor?.toIntOrNull() ?: 1
        val text = spec.text.trim()
        val words = ArrayList<String>()
        if (text.isNotEmpty()) words += text
        val withIds = ArrayList<Int>()
        val withoutIds = ArrayList<Int>()
        if (spec.include.isNotEmpty() || spec.exclude.isNotEmpty()) loadTags()
        for (t in spec.include) {
            val tid = tagIds[key(t)]
            // Without a known id the search still understands artist:"name" and tag:"name".
            if (tid != null) withIds += tid else words += (if (t.ns.trim().lowercase() == "artist") "artist:" else "tag:") + quoted(t.name)
        }
        for (t in spec.exclude) {
            val tid = tagIds[key(t)]
            if (tid != null) withoutIds += tid else words += "-tag:" + quoted(t.name)
        }
        val sort = spec.sort.ifEmpty { if (text.isEmpty()) "latest" else "best" }
        val types = spec.categories?.mapNotNull { typeIds[it] }?.distinct().orEmpty()
        val url = "$base/search".toHttpUrl().newBuilder().apply {
            if (words.isNotEmpty()) addQueryParameter("q", words.joinToString(" "))
            if (types.size == 1) addQueryParameter("type", types.first())
            if (withIds.isNotEmpty()) addQueryParameter("with", withIds.joinToString(","))
            if (withoutIds.isNotEmpty()) addQueryParameter("without", withoutIds.joinToString(","))
            if (sort != "best") addQueryParameter("sort", sort)
            if (page > 1) addQueryParameter("page", page.toString())
        }.build().toString()
        val doc = Jsoup.parse(Net.get(url), base)
        val all = parseCards(doc)
        // The site filters by one type at a time; a wider choice is narrowed here.
        val items = if (types.size > 1) all.filter { it.id.substringBefore('/') in types } else all
        val more = doc.selectFirst("a[rel=next][href]") != null
        return ListPage(items, if (more && all.isNotEmpty()) (page + 1).toString() else null)
    }

    private fun parseCards(doc: Document): List<Gallery> {
        val inGrid = doc.select("[data-grid] article[data-card]")
        // Without a result grid, take every card that is not part of a "related" carousel.
        val cards = if (inGrid.isNotEmpty()) inGrid.toList() else doc.select("article[data-card]").filter { it.closest("[data-carousel]") == null }
        val out = LinkedHashMap<String, Gallery>()
        for (card in cards) {
            val a = card.selectFirst("a.card-cover[href]") ?: continue
            val p = path(a.attr("href"))
            // Videos are listed next to the comics; there is nothing to read in them.
            if (!seriesPath.matches(p)) continue
            val img = a.selectFirst("img")
            val cover = img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() }
            val artist = card.selectFirst(".card-pop a[href*=/artist/]")?.let { tagOf(it) }?.takeIf { it.name != "unknown" }
            val tags = card.select(".card-pop a.chip[href]").mapNotNull { tagOf(it) }
            val type = p.substringBefore('/')
            out.putIfAbsent(
                p,
                Gallery(
                    sourceId = id,
                    id = p,
                    title = a.selectFirst("h3")?.text().orEmpty().ifEmpty { img?.attr("alt").orEmpty() },
                    thumb = absolute(cover),
                    category = typeIds.entries.firstOrNull { it.value == type }?.key.orEmpty(),
                    pages = card.selectFirst("span[title=Pages]")?.text().orEmpty().filter { it.isDigit() }.toIntOrNull() ?: 0,
                    uploader = artist?.name.orEmpty(),
                    tags = (listOfNotNull(artist) + tags).distinct(),
                ),
            )
        }
        return out.values.toList()
    }

    private fun isChapter(galleryId: String) = galleryId.count { it == '/' } >= 2

    private fun seriesOf(galleryId: String) = galleryId.split('/').take(2).joinToString("/")

    /** The chapters named in a series page, first chapter first. */
    private fun chaptersIn(doc: Document, series: String, cover: String): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (o in doc.select("select[data-preview-select] option[value]")) {
            val cid = o.attr("value").trim()
            if (cid.isEmpty() || cid.toLongOrNull() == null) continue
            out.putIfAbsent(
                cid,
                Gallery(
                    sourceId = id,
                    id = "$series/$cid",
                    title = o.text().replace("(latest)", "").trim().ifEmpty { "Chapter" },
                    thumb = cover,
                    category = "Chapter",
                    posted = o.attr("data-added"),
                ),
            )
        }
        if (out.isEmpty()) {
            // No chapter picker: fall back to the chapter the "read" links point at.
            val cid = doc.select("a[href*=/reader/]").firstNotNullOfOrNull { readerLink.find(it.attr("href"))?.groupValues?.get(1) }
            if (cid != null) out[cid] = Gallery(sourceId = id, id = "$series/$cid", title = "Chapter 1", thumb = cover, category = "Chapter")
        }
        // The site lists the newest chapter first.
        return out.values.toList().asReversed()
    }

    private suspend fun chapters(series: String): List<Gallery> {
        lastSeries?.let { if (it.first == series) return it.second }
        val doc = Jsoup.parse(Net.get("$base/$series"), base)
        val list = chaptersIn(doc, series, coverOf(doc))
        lastSeries = series to list
        return list
    }

    private fun coverOf(doc: Document): String {
        val img = doc.selectFirst("[data-book-cover] img")
        return absolute(img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() })
    }

    private class Reader(val pages: List<PageRef>, val series: String, val cover: String)

    private suspend fun reader(series: String, chapterId: String): Reader {
        val html = Net.get("$base/reader/${series.substringAfter('/')}/$chapterId/page-1")
        val raw = readerData.find(html)?.groupValues?.get(1).orEmpty()
        val data = try {
            if (raw.isBlank()) JSONObject() else JSONObject(raw)
        } catch (e: JSONException) {
            JSONObject()
        }
        val images = data.optJSONArray("images")
        val sizes = data.optJSONArray("sizes")
        val pages = ArrayList<PageRef>()
        if (images != null) {
            for (i in 0 until images.length()) {
                val url = if (images.isNull(i)) "" else absolute(images.optString(i))
                if (url.isEmpty()) continue
                val size = sizes?.optJSONArray(i)
                val w = size?.optInt(0) ?: 0
                val h = size?.optInt(1) ?: 0
                pages += PageRef(pages.size, url, thumbOf(url), if (w > 0 && h > 0) w.toFloat() / h else 0f)
            }
        }
        if (pages.isEmpty()) throw SourceException("No pages found. The chapter may be for members only.")
        val book = data.optJSONObject("book")
        return Reader(pages, book?.str("title").orEmpty(), absolute(book?.str("cover").orEmpty()))
    }

    /** The site keeps a small copy of every page in a "thumbnails" folder next to it. */
    private fun thumbOf(url: String): Thumb? {
        val clean = url.substringBefore('?')
        val cut = clean.lastIndexOf('/')
        if (cut < 0) return null
        val dir = clean.substring(0, cut)
        val file = clean.substring(cut + 1)
        val dot = file.lastIndexOf('.')
        if (dot <= 0) return null
        // Current uploads (".../c123-abc/0001.webp") keep the file name; older ones add "tmb" and are always jpg.
        return if (newUpload.containsMatchIn(dir)) Thumb("$dir/thumbnails/$file") else Thumb("$dir/thumbnails/${file.substring(0, dot)}tmb.jpg")
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        if (isChapter(g.id)) {
            val r = reader(seriesOf(g.id), g.id.substringAfterLast('/'))
            val info = ArrayList<Pair<String, String>>()
            if (r.series.isNotEmpty()) info += "Series" to r.series
            if (g.posted.isNotEmpty()) info += "Added" to g.posted
            info += "Length" to "${r.pages.size} pages"
            return GalleryDetail(
                gallery = g.copy(title = g.title.ifEmpty { r.series }, thumb = g.thumb.ifEmpty { r.cover }, pages = r.pages.size),
                pageCount = r.pages.size,
                chunkSize = r.pages.size.coerceAtLeast(1),
                firstPages = r.pages,
                info = info,
            )
        }

        val doc = Jsoup.parse(Net.get("$base/${g.id}"), base)
        val cover = coverOf(doc)
        val tags = ArrayList<Tag>()
        val info = ArrayList<Pair<String, String>>()
        // Artist, parody, character ... rows link to tag pages; the other rows are plain facts.
        for (row in doc.select("dl div:has(> dt)")) {
            val label = row.selectFirst("dt")?.text().orEmpty().trim().trimEnd(':')
            val dd = row.selectFirst("dd") ?: continue
            val linked = dd.select("a[href]").mapNotNull { tagOf(it) }
            if (linked.isNotEmpty()) {
                tags += linked.filter { !(it.ns == "artist" && it.name == "unknown") }
            } else if (label.isNotEmpty() && dd.text().isNotBlank()) {
                info += label to dd.text().trim()
            }
        }
        // The chips above the title; the ones inside "related" cards belong to other series.
        val chips = doc.select("[data-book-main] a.chip[href]").toList()
            .ifEmpty { doc.select("a.chip[href]").filter { it.closest("article") == null } }
        tags += chips.mapNotNull { tagOf(it) }
        val allTags = tags.distinct()

        val children = chaptersIn(doc, g.id, cover)
        lastSeries = g.id to children
        if (children.isEmpty()) throw SourceException("This series has no chapters to read.")
        if (children.size > 1) info += "Chapters" to children.size.toString()

        val gallery = g.copy(
            title = doc.selectFirst("h1#book-title")?.text().orEmpty().ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { cover },
            category = g.category.ifEmpty { typeIds.entries.firstOrNull { it.value == g.id.substringBefore('/') }?.key.orEmpty() },
            language = allTags.firstOrNull { it.ns == "language" }?.name.orEmpty(),
            uploader = allTags.firstOrNull { it.ns == "artist" }?.name.orEmpty(),
            tags = allTags,
        )
        if (children.size > 1) {
            return GalleryDetail(gallery = gallery, tags = allTags, pageCount = 0, info = info, children = children)
        }
        val r = reader(g.id, children.first().id.substringAfterLast('/'))
        info += "Length" to "${r.pages.size} pages"
        return GalleryDetail(
            gallery = gallery.copy(pages = r.pages.size),
            tags = allTags,
            pageCount = r.pages.size,
            chunkSize = r.pages.size.coerceAtLeast(1),
            firstPages = r.pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String = page.ref

    override suspend fun suggest(text: String): List<Tag> {
        loadTags()
        val q = text.trim().lowercase()
        return siteTags.filter { it.name.contains(q) }.sortedBy { !it.name.startsWith(q) }.take(12)
    }

    override fun webUrl(g: Gallery): String =
        if (isChapter(g.id)) "$base/reader/${seriesOf(g.id).substringAfter('/')}/${g.id.substringAfterLast('/')}/page-1" else "$base/${g.id}"
}
