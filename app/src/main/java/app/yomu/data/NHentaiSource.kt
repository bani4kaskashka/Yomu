package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Uses nhentai's public API v2 (https://nhentai.net/api/v2/docs), anonymously. */
class NHentaiSource : Source {
    override val id = "nh"
    override val name = "nhentai"
    private val api = "https://nhentai.net/api/v2"

    override val sorts = listOf(
        SortOption("date", "Newest"),
        SortOption("popular-today", "Popular today"),
        SortOption("popular-week", "Popular this week"),
        SortOption("popular-month", "Popular this month"),
        SortOption("popular", "Popular all time"),
    )
    override val languages = listOf("english", "japanese", "chinese")
    override val supportsPageRange = true

    @Volatile private var imageServers = listOf("https://i1.nhentai.net", "https://i2.nhentai.net", "https://i3.nhentai.net", "https://i4.nhentai.net")
    @Volatile private var thumbServers = listOf("https://t1.nhentai.net", "https://t2.nhentai.net", "https://t3.nhentai.net", "https://t4.nhentai.net")
    @Volatile private var cdnLoaded = false

    private val languageIds = mapOf(12227 to "english", 6346 to "japanese", 29963 to "chinese")

    private suspend fun cdn() {
        if (cdnLoaded) return
        try {
            val j = JSONObject(Net.get("$api/cdn"))
            j.optJSONArray("image_servers")?.strings()?.takeIf { it.isNotEmpty() }?.let { imageServers = it }
            j.optJSONArray("thumb_servers")?.strings()?.takeIf { it.isNotEmpty() }?.let { thumbServers = it }
        } catch (_: Exception) {
            // The defaults above are good enough.
        }
        cdnLoaded = true
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it).trimEnd('/') }.filter { it.isNotEmpty() }

    private fun pick(servers: List<String>, seed: Int): String = servers[Math.floorMod(seed, servers.size)]

    private fun term(t: Tag): String {
        val ns = when (t.ns) {
            "artist", "character", "parody", "group", "language", "category" -> t.ns
            else -> "tag"
        }
        return "$ns:\"${t.name}\""
    }

    private fun buildQuery(spec: SearchSpec): String {
        val parts = ArrayList<String>()
        if (spec.text.isNotBlank()) parts += spec.text.trim()
        spec.include.forEach { parts += term(it) }
        spec.exclude.forEach { parts += "-" + term(it) }
        if (spec.language.isNotEmpty()) parts += "language:${spec.language}"
        if (spec.minPages > 0) parts += "pages:>=${spec.minPages}"
        if (spec.maxPages > 0) parts += "pages:<=${spec.maxPages}"
        return parts.joinToString(" ")
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        cdn()
        val page = cursor?.toIntOrNull() ?: 1
        val sort = spec.sort.ifEmpty { "date" }
        val q = buildQuery(spec)
        val url = if (q.isEmpty() && sort == "date") {
            "$api/galleries?page=$page&per_page=25"
        } else {
            "$api/search".toHttpUrl().newBuilder()
                .addQueryParameter("query", q.ifEmpty { "pages:>0" })
                .addQueryParameter("sort", sort)
                .addQueryParameter("page", page.toString())
                .build().toString()
        }
        val j = JSONObject(Net.get(url))
        val arr = j.optJSONArray("result") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { o -> listItem(o) }
        val numPages = j.optInt("num_pages", page)
        return ListPage(items, if (page < numPages && items.isNotEmpty()) (page + 1).toString() else null)
    }

    private fun listItem(o: JSONObject): Gallery {
        val gid = o.optInt("id")
        val tagIds = o.optJSONArray("tag_ids")
        var language = ""
        if (tagIds != null) for (i in 0 until tagIds.length()) languageIds[tagIds.optInt(i)]?.let { language = it }
        return Gallery(
            sourceId = id,
            id = gid.toString(),
            token = o.optString("media_id"),
            title = o.optString("english_title").ifEmpty { o.optStringOrEmpty("japanese_title") },
            thumb = pick(thumbServers, gid) + "/" + o.optString("thumbnail").trimStart('/'),
            language = language,
            pages = o.optInt("num_pages"),
            favorites = o.optInt("num_favorites", -1),
        )
    }

    private fun JSONObject.optStringOrEmpty(key: String): String = if (isNull(key)) "" else optString(key)

    override suspend fun detail(g: Gallery): GalleryDetail {
        cdn()
        val j = JSONObject(Net.get("$api/galleries/${g.id}"))
        val gid = j.optInt("id")
        val title = j.optJSONObject("title")
        val tagArr = j.optJSONArray("tags") ?: JSONArray()
        val tags = (0 until tagArr.length()).mapNotNull { tagArr.optJSONObject(it) }.map { Tag(it.optString("type"), it.optString("name")) }
        val pageArr = j.optJSONArray("pages") ?: JSONArray()
        val imgHost = pick(imageServers, gid)
        val thumbHost = pick(thumbServers, gid)
        val pages = (0 until pageArr.length()).mapNotNull { pageArr.optJSONObject(it) }.mapIndexed { i, p ->
            val w = p.optInt("width")
            val h = p.optInt("height")
            PageRef(
                index = i,
                ref = imgHost + "/" + p.optString("path").trimStart('/'),
                thumb = Thumb(thumbHost + "/" + p.optString("thumbnail").trimStart('/'), w = p.optInt("thumbnail_width"), h = p.optInt("thumbnail_height")),
                ratio = if (w > 0 && h > 0) w.toFloat() / h else 0f,
            )
        }
        val posted = j.optLong("upload_date").takeIf { it > 0 }
            ?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(it * 1000)) }.orEmpty()
        val favorites = j.optInt("num_favorites", -1)
        val info = ArrayList<Pair<String, String>>()
        if (posted.isNotEmpty()) info += "Uploaded" to posted
        info += "Length" to "${pages.size} pages"
        if (favorites >= 0) info += "Favorites" to favorites.toString()
        j.optStringOrEmpty("scanlator").takeIf { it.isNotEmpty() }?.let { info += "Scanlator" to it }
        val cover = j.optJSONObject("cover")?.optString("path").orEmpty()
        val gallery = g.copy(
            token = j.optString("media_id").ifEmpty { g.token },
            title = title?.optString("pretty").orEmpty().ifEmpty { title?.optString("english").orEmpty() }.ifEmpty { g.title },
            thumb = if (g.thumb.isNotEmpty()) g.thumb else if (cover.isNotEmpty()) thumbHost + "/" + cover.trimStart('/') else "",
            category = tags.firstOrNull { it.ns == "category" }?.name.orEmpty(),
            language = tags.firstOrNull { it.ns == "language" && it.name != "translated" && it.name != "rewrite" }?.name.orEmpty(),
            pages = pages.size,
            favorites = favorites,
            posted = posted,
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            altTitle = title?.optString("english").orEmpty().takeIf { it != gallery.title }.orEmpty(),
            tags = tags,
            pageCount = pages.size,
            chunkSize = pages.size.coerceAtLeast(1),
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        if (attempt == 0) return page.ref
        // Same file, different mirror.
        val path = page.ref.substringAfter("://").substringAfter('/')
        val current = imageServers.indexOfFirst { page.ref.startsWith(it) }.coerceAtLeast(0)
        return pick(imageServers, current + attempt) + "/" + path
    }

    override suspend fun suggest(text: String): List<Tag> {
        if (text.length < 2) return emptyList()
        val body = JSONObject().put("query", text).put("limit", 12).toString()
        val arr = JSONArray(Net.postJson("$api/tags/search", body))
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { Tag(it.optString("type"), it.optString("name")) }
    }

    override fun webUrl(g: Gallery) = "https://nhentai.net/g/${g.id}/"
}
