package app.yomu.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * hentai2read.com puts the data of every page into the HTML as one JSON block (script data-page="app"); this reads that.
 *
 * A series has chapters. A gallery id is the series path ("original/123-some-title"), or that path plus a chapter id
 * ("original/123-some-title/4567") for one chapter. A series with a single chapter opens straight into its pages,
 * a series with several is a folder of chapters.
 */
class Hentai2ReadSource : Source {
    override val id = "h2r"
    override val name = "Hentai2Read"
    private val base = "https://hentai2read.com"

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
    private val typeIds = linkedMapOf("Original" to "original", "Doujinshi" to "doujinshi", "Image sets" to "imageset")
    override val categories: List<String> = typeIds.keys.toList()

    /** "namespace:name" -> the site's tag id, learned from the tag list and from every series seen. */
    private val tagIds = ConcurrentHashMap<String, Int>()
    @Volatile private var siteTags: List<Tag> = emptyList()
    @Volatile private var lastSeries: Pair<String, List<Gallery>>? = null

    private val pageData = Regex("<script\\b[^>]*\\bdata-page=[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
    private val newUpload = Regex("/c\\d+-[A-Za-z0-9]+$")

    private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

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

    /** The props of the page at [url]. */
    private suspend fun props(url: String): JSONObject {
        val raw = pageData.find(Net.get(url))?.groupValues?.get(1).orEmpty()
        if (raw.isBlank()) throw SourceException("Hentai2Read sent a page this app cannot read.")
        return try {
            JSONObject(raw).optJSONObject("props") ?: JSONObject()
        } catch (e: JSONException) {
            throw SourceException("Hentai2Read sent a page this app cannot read.")
        }
    }

    private fun ns(type: String) = when (type) {
        "", "content", "category", "tag" -> "tag"
        else -> type
    }

    private fun key(t: Tag) = ns(t.ns.trim().lowercase()) + ":" + t.name.trim().lowercase()

    /** A tag object of the site ({id, name, type}) as a Tag, remembering its id. */
    private fun tag(o: JSONObject): Tag? {
        val name = o.str("name").trim().lowercase()
        if (name.isEmpty()) return null
        val t = Tag(ns(o.str("type").lowercase()), name)
        val tid = o.optInt("id")
        if (tid > 0) tagIds[key(t)] = tid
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
            val tags = JSONArray(body).objects().mapNotNull { tag(it) }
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
        val books = props(url).optJSONObject("books")
        val all = books?.optJSONArray("data").objects()
        var items = all.mapNotNull { book(it) }
        // The site filters by one type at a time; a wider choice is narrowed here.
        if (types.size > 1) items = items.filter { path(it.id).substringBefore('/') in types }
        val next = books?.optJSONObject("links")?.str("next").orEmpty()
        return ListPage(items, if (next.isNotEmpty() && all.isNotEmpty()) (page + 1).toString() else null)
    }

    private fun book(o: JSONObject): Gallery? {
        val p = path(o.str("url"))
        // Videos are listed next to the comics; there is nothing to read in them.
        if (p.count { it == '/' } != 1 || o.str("type") == "video") return null
        val artist = o.optJSONObject("artist")?.let { tag(it) }?.takeIf { it.name != "unknown" }
        return Gallery(
            sourceId = id,
            id = p,
            title = o.str("title"),
            thumb = absolute(o.str("cover")),
            category = o.str("typeLabel"),
            pages = o.optInt("pageCount"),
            rating = o.optDouble("rating", -1.0).toFloat(),
            uploader = artist?.name.orEmpty(),
            tags = listOfNotNull(artist),
        )
    }

    private fun isChapter(galleryId: String) = galleryId.count { it == '/' } >= 2

    private fun seriesOf(galleryId: String) = galleryId.split('/').take(2).joinToString("/")

    private fun chapterGallery(series: String, cover: String, c: JSONObject): Gallery? {
        val cid = c.str("id")
        if (cid.isEmpty()) return null
        val number = c.str("number")
        val title = c.str("title").trim()
        val label = (if (number.isNotEmpty()) "Chapter $number" else "Chapter") + (if (title.isNotEmpty()) ": $title" else "")
        return Gallery(
            sourceId = id,
            id = "$series/$cid",
            title = label,
            thumb = cover,
            category = if (c.optBoolean("isMembers")) "Members only" else "Chapter",
            posted = c.str("date"),
        )
    }

    /** The chapters of a series, first chapter first. */
    private suspend fun chapters(series: String): List<Gallery> {
        lastSeries?.let { if (it.first == series) return it.second }
        val p = props("$base/$series")
        val cover = absolute(p.optJSONObject("book")?.str("cover").orEmpty())
        // The site lists the newest chapter first.
        val list = p.optJSONArray("chapters").objects().mapNotNull { chapterGallery(series, cover, it) }.asReversed()
        lastSeries = series to list
        return list
    }

    private class Reader(val pages: List<PageRef>, val series: String, val label: String, val cover: String)

    private suspend fun reader(series: String, chapterId: String): Reader {
        val p = props("$base/reader/${series.substringAfter('/')}/$chapterId/page-1")
        val images = p.optJSONArray("images")
        val sizes = p.optJSONArray("sizes")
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
        return Reader(
            pages = pages,
            series = p.optJSONObject("book")?.str("title").orEmpty(),
            label = p.optJSONObject("chapter")?.str("label").orEmpty(),
            cover = absolute(p.optJSONObject("book")?.str("cover").orEmpty()),
        )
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
                gallery = g.copy(title = g.title.ifEmpty { r.label }.ifEmpty { r.series }, thumb = g.thumb.ifEmpty { r.cover }, pages = r.pages.size),
                pageCount = r.pages.size,
                chunkSize = r.pages.size.coerceAtLeast(1),
                firstPages = r.pages,
                info = info,
            )
        }

        val p = props("$base/${g.id}")
        val book = p.optJSONObject("book") ?: throw SourceException("Hentai2Read sent a page this app cannot read.")
        val groups = book.optJSONArray("groups").objects()
        val tags = (groups.flatMap { it.optJSONArray("tags").objects() } + book.optJSONArray("tags").objects())
            .mapNotNull { tag(it) }.filter { !(it.ns == "artist" && it.name == "unknown") }.distinct()
        val cover = absolute(book.str("cover"))
        val children = p.optJSONArray("chapters").objects().mapNotNull { chapterGallery(g.id, cover, it) }.asReversed()
        lastSeries = g.id to children
        if (children.isEmpty()) throw SourceException("This series has no chapters to read.")

        val stats = p.optJSONObject("stats")
        val rating = stats?.optDouble("rating", -1.0)?.toFloat() ?: g.rating
        val total = book.optInt("pageCount")
        val info = ArrayList<Pair<String, String>>()
        book.optJSONObject("type")?.str("label")?.takeIf { it.isNotEmpty() }?.let { info += "Type" to it }
        book.optJSONObject("status")?.str("label")?.takeIf { it.isNotEmpty() }?.let { info += "Status" to it }
        book.str("year").takeIf { it.isNotEmpty() && it != "0" }?.let { info += "Released" to it }
        stats?.str("updated")?.takeIf { it.isNotEmpty() }?.let { info += "Updated" to it }
        if (children.size > 1) info += "Chapters" to children.size.toString()
        if (total > 0) info += "Length" to "$total pages"
        stats?.optInt("views", -1)?.takeIf { it >= 0 }?.let { info += "Views" to it.toString() }
        val ratings = stats?.optInt("ratings") ?: 0
        if (rating > 0 && ratings > 0) info += "Rating" to "$rating ($ratings votes)"

        val alt = when (val a = book.opt("alt")) {
            is String -> a
            is JSONArray -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.joinToString(" / ")
            else -> ""
        }
        val gallery = g.copy(
            title = book.str("title").ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { cover },
            category = book.optJSONObject("type")?.str("label").orEmpty().ifEmpty { g.category },
            language = tags.firstOrNull { it.ns == "language" }?.name.orEmpty(),
            rating = rating,
            uploader = tags.firstOrNull { it.ns == "artist" }?.name.orEmpty(),
            tags = tags,
        )

        if (children.size > 1) {
            return GalleryDetail(gallery = gallery.copy(pages = total), altTitle = alt, tags = tags, pageCount = 0, info = info, children = children)
        }
        val only = children.first()
        if (only.category == "Members only") throw SourceException("This chapter is for members only on Hentai2Read.")
        val r = reader(g.id, only.id.substringAfterLast('/'))
        return GalleryDetail(
            gallery = gallery.copy(pages = r.pages.size),
            altTitle = alt,
            tags = tags,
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
