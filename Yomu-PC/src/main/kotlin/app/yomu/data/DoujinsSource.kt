package app.yomu.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Doujins.com. A gallery id is its page path, "series-slug/title-slug-12345". The newest galleries come from the
 * site's own JSON feed (/folders?start=..&end=.., by upload day); searches, tags, artists and series are HTML lists.
 * Full pictures have addresses that the site signs for one hour, so they are read from the gallery page on demand.
 * Galleries marked for paying members only are left out of every list.
 */
class DoujinsSource : Source {
    override val id = "dj"
    override val name = "Doujins"
    private val base = "https://doujins.com"

    override val sorts = listOf(
        SortOption("new", "Newest"),
        SortOption("views", "Most viewed"),
        SortOption("rating", "Top rated"),
        SortOption("week", "Top this week", usesQuery = false),
        SortOption("month", "Top this month", usesQuery = false),
        SortOption("year", "Top this year", usesQuery = false),
        SortOption("all", "Top of all time", usesQuery = false),
    )
    override val supportsExclude = false

    private val topPaths = mapOf("week" to "/top", "month" to "/top/month", "year" to "/top/year", "all" to "/top/all")

    private val galleryPath = Regex("[a-z0-9-]+/[^/]+-\\d+")
    private val seriesPath = Regex("[a-z0-9-]+-\\d+")
    private val notSeries = setOf("blog", "tags", "artists", "top", "series", "searches", "similar", "comments", "requests")

    /** Lowercase tag name to the id used by /searches?tag_id=. */
    private val tagIds = ConcurrentHashMap<String, Int>()
    /** "artist:name" or "parody:name" (lowercase) to the page path of that artist or series. */
    private val paths = ConcurrentHashMap<String, String>()
    private val warmLock = Mutex()
    @Volatile private var warmed = false

    /** Signed picture addresses of a gallery, by page token, and when they were read. */
    private class Signed(val at: Long, val files: Map<String, String>)

    private val signed = ConcurrentHashMap<String, Signed>()
    private val signLock = Mutex()

    // ---- listing ----

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val sort = spec.sort.ifEmpty { "new" }
        if (cursor != null && cursor.startsWith("t:")) return newest(cursor.removePrefix("t:").toLongOrNull(), spec)
        val words = (listOf(spec.text.trim()) + spec.include.map { it.name.trim() }).filter { it.isNotEmpty() }.joinToString(" ")
        val url = when {
            cursor != null -> absolute(cursor)
            topPaths.containsKey(sort) -> base + topPaths.getValue(sort)
            spec.text.isNotBlank() -> searchUrl(words, sort)
            spec.include.isNotEmpty() -> tagUrl(spec.include.first(), sort) ?: searchUrl(words, sort)
            sort == "new" -> return newest(null, spec)
            // The site has no site-wide list by views or rating other than its all-time top list.
            else -> "$base/top/all"
        }
        var doc = Jsoup.parse(Net.get(url), base)
        var items = parseItems(doc)
        var next = nextLink(doc)
        var hops = 0
        // Members-only galleries are skipped, which can leave a page empty; look a little further.
        while (items.isEmpty() && next != null && hops < 2) {
            delay(300)
            doc = Jsoup.parse(Net.get(absolute(next)), base)
            items = parseItems(doc)
            next = nextLink(doc)
            hops++
        }
        return ListPage(items, if (items.isEmpty()) null else next)
    }

    private fun nextLink(doc: Document): String? =
        doc.selectFirst("a.page-link[rel=next]")?.attr("href")?.takeIf { it.isNotBlank() }

    private fun sortParam(sort: String) = when (sort) {
        "views" -> "-cached_views"
        "rating" -> "-cached_score"
        else -> "-created_at"
    }

    private fun searchUrl(words: String, sort: String): String =
        "$base/searches".toHttpUrl().newBuilder()
            .addQueryParameter("words", words)
            .addQueryParameter("sort", sortParam(sort))
            .build().toString()

    /** Listing page of one tag, artist or series; null when we cannot tell where it is. */
    private suspend fun tagUrl(t: Tag, sort: String): String? {
        val tagName = t.name.trim().lowercase()
        if (tagName.isEmpty()) return null
        when (t.ns) {
            "artist" -> {
                // The site writes artist pages as /artists/First+Last; any letter case works.
                val path = paths["artist:$tagName"] ?: ("artists/" + URLEncoder.encode(tagName, "UTF-8"))
                return "$base/$path"
            }
            "parody" -> {
                if (paths["parody:$tagName"] == null) warmUp()
                return paths["parody:$tagName"]?.let { "$base/$it?sort=${sortParam(sort)}" }
            }
        }
        if (tagIds[tagName] == null) warmUp()
        return tagIds[tagName]?.let { "$base/searches?tag_id=$it&sort=${sortParam(sort)}" }
    }

    /** The "next page" link of a listing, checked to be a URL on this site. */
    private fun absolute(link: String): String {
        val full = when {
            link.startsWith("$base/") -> link
            link.startsWith("/") && !link.startsWith("//") -> base + link
            else -> throw SourceException("Could not load the next page.")
        }
        return full.toHttpUrlOrNull()?.toString() ?: throw SourceException("Could not load the next page.")
    }

    /** Site path of a link, without query and slashes, or null when it leaves the site. */
    private fun pathOf(href: String): String? {
        val h = href.trim()
        val local = when {
            h.startsWith("$base/") -> h.removePrefix(base)
            h.startsWith("/") && !h.startsWith("//") -> h
            else -> return null
        }
        return local.substringBefore('#').substringBefore('?').trim('/').takeIf { it.isNotEmpty() }
    }

    private fun https(url: String): String {
        val u = url.trim()
        return when {
            u.startsWith("https://") -> u
            u.startsWith("http://") -> "https://" + u.removePrefix("http://")
            u.startsWith("//") -> "https:$u"
            else -> ""
        }
    }

    /** Free galleries of an HTML list (search, tag, artist, series, top). */
    private fun parseItems(doc: Document): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (box in doc.select("div.thumbnail-doujin")) {
            val col = box.parent()
            // Members-only galleries sit in "premium-folder" columns and carry a star.
            if (col != null && (col.hasClass("premium-folder") || col.selectFirst(".member-star") != null)) continue
            if (box.selectFirst(".member-star") != null) continue
            val a = box.selectFirst("a[href]") ?: continue
            val path = pathOf(a.attr("href")) ?: continue
            if (!galleryPath.matches(path) || path.substringBefore('/') in notSeries) continue
            val img = a.selectFirst("img")
            val lines = col?.select(".single-line strong")?.map { it.text().trim() }.orEmpty()
            out.putIfAbsent(
                path,
                Gallery(
                    sourceId = id,
                    id = path,
                    title = (a.selectFirst(".title .text") ?: a.selectFirst(".title"))?.text().orEmpty().trim(),
                    thumb = https(img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() }),
                    category = lines.firstOrNull { !it.startsWith("Artist:") }.orEmpty(),
                    uploader = lines.firstOrNull { it.startsWith("Artist:") }?.removePrefix("Artist:")?.trim().orEmpty(),
                ),
            )
        }
        return out.values.toList()
    }

    // ---- newest, from the JSON feed ----

    /** Newest galleries, walking back in time. [endCursor] is the (exclusive) end of the time window in epoch seconds. */
    private suspend fun newest(endCursor: Long?, spec: SearchSpec): ListPage {
        val day = 86400L
        var end = endCursor ?: ((System.currentTimeMillis() / 1000 / day + 1) * day)
        var span = 2 * day
        val blocked = spec.exclude.map { it.name.trim().lowercase() }.toSet()
        for (attempt in 0 until 5) {
            if (attempt > 0) delay(300)
            val start = end - span
            val items = folders(start, end - 1).filter { g -> blocked.isEmpty() || g.tags.none { it.name in blocked } }
            if (items.isNotEmpty()) return ListPage(items, "t:$start")
            // Nothing was uploaded in this window: look further back, in bigger steps.
            end = start
            span = (span * 2).coerceAtMost(16 * day)
        }
        return ListPage(emptyList(), null)
    }

    /** Free galleries uploaded between [start] and [end] (epoch seconds), newest first. */
    private suspend fun folders(start: Long, end: Long): List<Gallery> {
        val body = Net.get("$base/folders?start=$start&end=$end")
        val root = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw SourceException("Doujins sent an unexpected answer.")
        }
        val out = LinkedHashMap<String, Gallery>()
        for (key in listOf("folders", "data")) {
            val arr = root.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                // member = 1 marks galleries for paying members.
                if (o.optInt("member") != 0) continue
                val path = pathOf(o.optString("link")) ?: continue
                if (!galleryPath.matches(path)) continue
                val series = if (o.isNull("series")) "" else o.optString("series").trim()
                val parent = o.optInt("parent_id")
                if (series.isNotEmpty() && parent > 0) paths.putIfAbsent("parody:${series.lowercase()}", "${path.substringBefore('/')}-$parent")
                val tags = ArrayList<Tag>()
                val tagArr = o.optJSONArray("tags") ?: JSONArray()
                for (k in 0 until tagArr.length()) {
                    val t = tagArr.optJSONObject(k) ?: continue
                    val tagName = t.optString("tag").trim().lowercase()
                    if (tagName.isEmpty()) continue
                    tags += Tag("tag", tagName)
                    if (t.optInt("id") > 0) tagIds.putIfAbsent(tagName, t.optInt("id"))
                }
                val score = o.optDouble("cached_score", -1.0)
                out.putIfAbsent(
                    path,
                    Gallery(
                        sourceId = id,
                        id = path,
                        title = o.optString("name").trim(),
                        thumb = https(o.optString("thumbnail")),
                        category = series,
                        pages = o.optInt("objects_count"),
                        rating = if (score >= 0.0) (score / 20.0).toFloat() else -1f,
                        posted = o.optString("created_at").take(10),
                        uploader = if (o.isNull("artistList")) "" else o.optString("artistList").trim(),
                        tags = tags,
                    ),
                )
            }
        }
        // Newer galleries have higher numbers.
        return out.values.sortedByDescending { it.id.substringAfterLast('-').toLongOrNull() ?: 0L }
    }

    // ---- one gallery ----

    private class Page(val gallery: Gallery, val tags: List<Tag>, val pages: List<PageRef>, val info: List<Pair<String, String>>)

    /** Reads a gallery page and remembers its signed picture addresses. */
    private suspend fun load(g: Gallery): Page {
        val doc = Jsoup.parse(Net.get("$base/${g.id}"), base)
        val files = LinkedHashMap<String, String>()
        val pages = ArrayList<PageRef>()
        for (img in doc.select("img.doujin[data-file]")) {
            val file = https(img.attr("data-file"))
            if (file.isEmpty()) continue
            val token = img.attr("data-link").removePrefix("#").ifEmpty { file.substringAfterLast('/').substringBefore('?') }
            if (files.containsKey(token)) continue
            files[token] = file
            val th = https(img.attr("data-thumb"))
            pages += PageRef(pages.size, token, if (th.isEmpty()) null else Thumb(th))
        }
        if (signed.size > 30) signed.clear()
        signed[g.id] = Signed(System.currentTimeMillis(), files)

        val tags = ArrayList<Tag>()
        val crumbs = doc.selectFirst(".folder-title")?.select("a[href]").orEmpty()
        var series = ""
        crumbs.firstOrNull()?.let { a ->
            val path = pathOf(a.attr("href"))
            val seriesName = a.text().trim()
            if (crumbs.size > 1 && path != null && seriesPath.matches(path) && seriesName.isNotEmpty()) {
                series = seriesName
                tags += Tag("parody", seriesName.lowercase())
                paths["parody:${seriesName.lowercase()}"] = path
            }
        }
        val artists = ArrayList<String>()
        for (a in doc.select(".gallery-artist a[href]")) {
            val artist = a.text().trim()
            if (artist.isEmpty()) continue
            artists += artist
            tags += Tag("artist", artist.lowercase())
            pathOf(a.attr("href"))?.takeIf { it.startsWith("artists/") }?.let { paths["artist:${artist.lowercase()}"] = it }
        }
        for (a in doc.select("li.tag-area a[href*=tag_id=]")) {
            val tagName = a.text().trim().lowercase()
            if (tagName.isEmpty()) continue
            tags += Tag("tag", tagName)
            Regex("tag_id=(\\d+)").find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()?.let { tagIds[tagName] = it }
        }

        val percent = doc.selectFirst(".mark-percent")?.text()?.trim()?.removeSuffix("%")?.toFloatOrNull()
        val info = ArrayList<Pair<String, String>>()
        info += "Pages" to pages.size.toString()
        if (artists.isNotEmpty()) info += "Artist" to artists.joinToString(", ")
        if (series.isNotEmpty()) info += "Series" to series
        if (percent != null) info += "Rating" to "${percent.toInt()}%"
        if (g.posted.isNotEmpty()) info += "Uploaded" to g.posted

        val gallery = g.copy(
            title = crumbs.lastOrNull()?.text()?.trim().orEmpty().ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { pages.firstOrNull()?.thumb?.url.orEmpty() },
            category = series.ifEmpty { g.category },
            uploader = artists.joinToString(", ").ifEmpty { g.uploader },
            pages = pages.size,
            rating = if (percent != null) percent / 20f else g.rating,
            tags = tags.distinct(),
        )
        return Page(gallery, tags.distinct(), pages, info)
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val p = load(g)
        if (p.pages.isEmpty()) throw SourceException("No pages to show. This gallery may be for Doujins members only.")
        return GalleryDetail(
            gallery = p.gallery,
            tags = p.tags,
            pageCount = p.pages.size,
            chunkSize = p.pages.size,
            firstPages = p.pages,
            info = p.info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    private fun freshFiles(g: Gallery, maxAgeMs: Long): Map<String, String>? =
        signed[g.id]?.takeIf { System.currentTimeMillis() - it.at < maxAgeMs }?.files

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        // Addresses are valid for an hour. After a failed load ask for new ones, but not more than once a minute.
        val maxAge = if (attempt == 0) 40 * 60_000L else 60_000L
        val files = freshFiles(g, maxAge) ?: signLock.withLock {
            freshFiles(g, maxAge) ?: run {
                load(g)
                signed[g.id]?.files.orEmpty()
            }
        }
        return files[page.ref] ?: throw SourceException("This page is no longer in the gallery.")
    }

    // ---- tags ----

    /** Learns tag ids and series pages from the newest uploads and the site's tag page. Runs once. */
    private suspend fun warmUp() {
        if (warmed) return
        warmLock.withLock {
            if (warmed) return@withLock
            try {
                val day = 86400L
                val end = (System.currentTimeMillis() / 1000 / day + 1) * day
                folders(end - 3 * day, end - 1)
                delay(300)
                val doc = Jsoup.parse(Net.get("$base/tags"), base)
                for (a in doc.select("a[href^=/tags/]")) {
                    val number = Regex("-(\\d+)$").find(pathOf(a.attr("href")).orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: continue
                    val tagName = (a.selectFirst(".title .text") ?: a.selectFirst(".title"))?.text().orEmpty().trim().lowercase()
                    if (tagName.isNotEmpty()) tagIds.putIfAbsent(tagName, number)
                }
            } catch (_: SourceException) {
                // Work with what we have.
            }
            warmed = true
        }
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        warmUp()
        val all = tagIds.keys.map { Tag("tag", it) } +
            paths.keys.map { Tag(it.substringBefore(':'), it.substringAfter(':')) }
        return all.filter { it.name.contains(q) }
            .sortedWith(compareBy<Tag>({ !it.name.startsWith(q) }, { it.ns != "tag" }, { it.name }))
            .take(12)
    }

    override fun webUrl(g: Gallery) = "$base/${g.id}"
}
