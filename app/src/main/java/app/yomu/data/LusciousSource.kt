package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Uses the JSON API that luscious.net documents at https://www.luscious.net/api/v1/openapi.json, anonymously.
 * Listings are limited to manga albums (album_type = manga), which keeps the photo sets out.
 * Anonymous visitors get pictures up to 1280 px wide (AVIF on current uploads); the originals need an account.
 */
class LusciousSource : Source {
    override val id = "lu"
    override val name = "Luscious"
    private val site = "https://www.luscious.net"
    private val api = "$site/api/v1"

    override val sorts = listOf(
        SortOption("date_newest", "Newest"),
        SortOption("date_trending", "Trending"),
        SortOption("rating_30_days", "Top rated this month"),
        SortOption("rating_all_time", "Top rated"),
        SortOption("views_all_time", "Most viewed"),
        SortOption("search_score", "Best match"),
    )

    /** The site's own language ids. */
    private val languageIds = linkedMapOf(
        "english" to 1, "japanese" to 2, "spanish" to 3, "italian" to 4, "german" to 5, "french" to 6,
        "russian" to 7, "chinese" to 8, "korean" to 9, "portuguese" to 100, "thai" to 101,
    )
    override val languages: List<String> = languageIds.keys.toList()
    override val coverRatio = 0.8f

    /** Tag -> the site's tag id, learned from every album, detail and suggestion seen. */
    private val tagIds = ConcurrentHashMap<Tag, String>()
    private val plainId = Regex("[a-z0-9_]+")

    private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun absolute(u: String) = when {
        u.isEmpty() -> ""
        u.startsWith("http") -> u
        u.startsWith("//") -> "https:$u"
        u.startsWith("/") -> site + u
        else -> "$site/$u"
    }

    private fun filter(name: String, value: String) = JSONObject().put("name", name).put("value", value)

    private fun date(seconds: Double): String =
        if (seconds <= 0) "" else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date((seconds * 1000).toLong()))

    /** The site writes "Japanese / (native name)"; this keeps "japanese". */
    private fun language(o: JSONObject): String =
        o.optJSONObject("language")?.str("title").orEmpty().substringBefore('/').trim().lowercase()

    private fun tag(o: JSONObject): Tag? {
        val tid = o.str("id")
        val text = o.str("text")
        if (tid.isEmpty() || text.isEmpty()) return null
        val category = o.str("category")
        // Categorised tags read "Artist: name".
        val shown = if (category.isNotEmpty() && text.startsWith("$category:", ignoreCase = true)) text.substring(category.length + 1) else text
        val t = Tag(if (category.isEmpty()) "tag" else category.trim().lowercase(), shown.trim().lowercase())
        if (t.name.isEmpty()) return null
        val known = tagIds[t]
        // Some tags exist twice; the id made only of letters, digits and underscores is the one in use.
        if (known == null || (!plainId.matches(known) && plainId.matches(tid))) tagIds[t] = tid
        return t
    }

    private fun tags(arr: JSONArray?): List<Tag> = arr.objects().mapNotNull { tag(it) }.distinct()

    private suspend fun searchTags(text: String, limit: Int): List<Tag> {
        val url = "$api/tag/search".toHttpUrl().newBuilder()
            .addQueryParameter("text", text)
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("kind", "album")
            .build().toString()
        return tags(JSONObject(Net.get(url)).optJSONArray("tags"))
    }

    private suspend fun tagId(t: Tag): String {
        val key = Tag(if (t.ns.isEmpty()) "tag" else t.ns.trim().lowercase(), t.name.trim().lowercase())
        tagIds[key]?.let { return it }
        try {
            searchTags(key.name, 25)
        } catch (_: Exception) {
            // Fall through to the usual id shape.
        }
        tagIds[key]?.let { return it }
        val slug = key.name.replace(Regex("[^a-z0-9]+"), "_").trim('_')
        return if (key.ns == "tag") slug else "${key.ns}_$slug"
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val text = spec.text.trim()
        val display = spec.sort.ifEmpty { if (text.isEmpty()) "date_newest" else "search_score" }
        val filters = JSONArray()
        filters.put(filter("album_type", "manga"))
        if (text.isNotEmpty()) filters.put(filter("search_query", text))
        val tagged = StringBuilder()
        for (t in spec.include) tagged.append('+').append(tagId(t))
        for (t in spec.exclude) tagged.append('-').append(tagId(t))
        if (tagged.isNotEmpty()) filters.put(filter("tagged", tagged.toString()))
        languageIds[spec.language.trim().lowercase()]?.let { filters.put(filter("language_ids", "+$it")) }
        val body = JSONObject().put("display", display).put("filters", filters).put("page", page)
        val j = JSONObject(Net.postJson("$api/album/list", body.toString()))
        val items = j.optJSONArray("items").objects().map { album(it) }.filter { it.id.isNotEmpty() }
        val more = j.optJSONObject("info")?.optBoolean("has_next_page") == true
        return ListPage(items, if (more && items.isNotEmpty()) (page + 1).toString() else null)
    }

    private fun album(o: JSONObject): Gallery {
        val genres = o.optJSONArray("genres").objects().map { it.str("title") }.filter { it.isNotEmpty() && it != "No Genre Given" }
        return Gallery(
            sourceId = id,
            id = o.str("id"),
            // The album's path on the site, for webUrl.
            token = o.str("url"),
            title = o.str("title"),
            thumb = absolute(o.optJSONObject("cover")?.str("url").orEmpty()),
            category = genres.firstOrNull().orEmpty(),
            language = language(o),
            pages = o.optInt("number_of_pictures"),
            favorites = o.optInt("number_of_favorites", -1),
            posted = date(o.optDouble("created", 0.0)),
            uploader = o.optJSONObject("created_by")?.let { u -> u.str("display_name").ifEmpty { u.str("name") } }.orEmpty(),
            tags = tags(o.optJSONArray("tags")),
        )
    }

    private class PicturePage(val pages: List<PageRef>, val total: Int, val perPage: Int)

    /** Pictures of an album in reading order, 50 to a page. */
    private suspend fun pictures(albumId: String, page: Int): PicturePage {
        val body = JSONObject()
            .put("display", "position")
            .put("filters", JSONArray().put(filter("album_id", albumId)))
            .put("page", page)
        val j = JSONObject(Net.postJson("$api/picture/list_in_album", body.toString()))
        val info = j.optJSONObject("info")
        val perPage = (info?.optInt("items_per_page", 50) ?: 50).coerceAtLeast(1)
        val start = (page - 1) * perPage
        val refs = ArrayList<PageRef>()
        for (p in j.optJSONArray("items").objects()) {
            val thumbs = p.optJSONArray("thumbnails").objects()
                .filter { it.str("url").isNotEmpty() }
                .sortedByDescending { it.optInt("width") }
            // Largest first; image() walks down the list when a load fails.
            val urls = (thumbs.map { absolute(it.str("url")) } + listOf(absolute(p.str("url_to_original"))))
                .filter { it.isNotEmpty() }.distinct()
            if (urls.isEmpty()) continue
            val small = thumbs.lastOrNull()
            val w = p.optInt("width")
            val h = p.optInt("height")
            refs += PageRef(
                index = start + refs.size,
                ref = urls.joinToString(" "),
                thumb = small?.let { Thumb(absolute(it.str("url")), w = it.optInt("width"), h = it.optInt("height")) },
                ratio = if (w > 0 && h > 0) w.toFloat() / h else 0f,
            )
        }
        return PicturePage(refs, info?.optInt("total_items", refs.size) ?: refs.size, perPage)
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val url = "$api/album/get".toHttpUrl().newBuilder().addQueryParameter("id", g.id).build().toString()
        val a = JSONObject(Net.get(url))
        val first = pictures(g.id, 1)
        val count = if (first.pages.isEmpty()) 0 else maxOf(first.total, first.pages.size)
        val listed = album(a)
        val genres = a.optJSONArray("genres").objects().map { it.str("title") }.filter { it.isNotEmpty() && it != "No Genre Given" }
        val info = ArrayList<Pair<String, String>>()
        if (listed.posted.isNotEmpty()) info += "Uploaded" to listed.posted
        info += "Length" to "$count pages"
        if (listed.favorites >= 0) info += "Favorites" to listed.favorites.toString()
        if (listed.language.isNotEmpty()) info += "Language" to listed.language
        if (genres.isNotEmpty()) info += "Genres" to genres.joinToString(", ")
        if (listed.uploader.isNotEmpty()) info += "Uploader" to listed.uploader
        val gallery = listed.copy(
            token = listed.token.ifEmpty { g.token },
            title = listed.title.ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { listed.thumb },
            pages = count,
        )
        return GalleryDetail(
            gallery = gallery,
            tags = gallery.tags,
            pageCount = count,
            chunkSize = first.perPage,
            firstPages = first.pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = pictures(g.id, chunk + 1).pages

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        val urls = page.ref.split(' ').filter { it.isNotEmpty() }
        if (urls.isEmpty()) throw SourceException("This page has no image.")
        return urls[Math.floorMod(attempt, urls.size)]
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim()
        if (q.length < 2) return emptyList()
        return searchTags(q, 12)
    }

    override fun webUrl(g: Gallery) = if (g.token.startsWith("/")) site + g.token else "$site/albums/${g.id}/"
}
