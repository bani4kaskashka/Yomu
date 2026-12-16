package app.yomu.data

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap

/**
 * 9hentai.so: listings and tag lookups come from the site's own JSON endpoints (the ones its search page calls),
 * gallery details from the gallery page. A gallery id is the number in /g/<id>/.
 * Pictures are plain files: <image_server>/<n>.jpg, thumbnails <image_server>/preview/<n>t.jpg.
 */
class NineHentaiSource : Source {
    override val id = "9h"
    override val name = "9Hentai"
    private val base = "https://9hentai.so"

    override val sorts = listOf(
        SortOption("new", "Newest"),
        SortOption("popular", "Popular right now"),
        SortOption("fav", "Most favorited"),
        SortOption("views", "Most viewed"),
        SortOption("title", "A to Z"),
    )
    override val supportsPageRange = true

    private val sortCodes = mapOf("new" to 0, "popular" to 1, "fav" to 2, "views" to 3, "title" to 4)

    /** The site's numeric tag types. */
    private val typeOfNs = mapOf("tag" to 1, "group" to 2, "parody" to 3, "artist" to 4, "character" to 5, "category" to 6, "language" to 7)
    private val nsOfType = typeOfNs.entries.associate { it.value to it.key }
    private val nsOfLabel = mapOf(
        "tag" to "tag", "tags" to "tag",
        "group" to "group", "groups" to "group",
        "parody" to "parody", "parodies" to "parody",
        "artist" to "artist", "artists" to "artist",
        "character" to "character", "characters" to "character",
        "category" to "category", "categories" to "category",
        "language" to "language", "languages" to "language",
    )

    private class SiteTag(val id: Int, val name: String, val type: Int) {
        fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("type", type)
    }

    /** "type:name" to the tag as the site knows it; searches need the numeric id. */
    private val known = ConcurrentHashMap<String, SiteTag>()
    private val tagHref = Regex("/t/(\\d+)/?$")

    private fun key(type: Int, name: String) = "$type:${name.trim().lowercase()}"

    private fun typeOf(t: Tag) = typeOfNs[t.ns] ?: 1

    private fun remember(o: JSONObject): SiteTag? {
        val tagId = o.optInt("id")
        val tagName = o.optString("name").trim()
        val type = o.optInt("type", 1)
        if (tagId <= 0 || tagName.isEmpty()) return null
        val tag = SiteTag(tagId, tagName, type)
        known[key(type, tagName)] = tag
        return tag
    }

    private fun toTag(t: SiteTag) = Tag(nsOfType[t.type] ?: "tag", t.name.lowercase())

    private suspend fun api(path: String, body: JSONObject): JSONObject {
        val text = Net.postJson("$base/api/$path", body.toString())
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            throw SourceException("9Hentai sent an unexpected answer.")
        }
    }

    /** Finds the site's tag for [t], asking the tag list when it has not been seen yet. */
    private suspend fun resolve(t: Tag): SiteTag? {
        val type = typeOf(t)
        val wanted = t.name.trim().lowercase()
        if (wanted.isEmpty()) return null
        known[key(type, wanted)]?.let { return it }
        return try {
            val search = JSONObject().put("text", wanted).put("page", 0).put("letter", "").put("sort", 0).put("uses", 1)
            val arr = api("getTags", JSONObject().put("search", search).put("type", type)).optJSONArray("results") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { remember(it) }
            known[key(type, wanted)]
        } catch (_: SourceException) {
            null
        }
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 0
        val included = JSONArray()
        val excluded = JSONArray()
        val words = ArrayList<String>()
        if (spec.text.isNotBlank()) words += spec.text.trim()
        for (t in spec.include) {
            val tag = resolve(t)
            // A tag the site does not know is searched as plain words instead.
            if (tag != null) included.put(tag.json()) else words += t.name
        }
        for (t in spec.exclude) resolve(t)?.let { excluded.put(it.json()) }

        val range = JSONArray().put(spec.minPages.coerceAtLeast(0)).put(if (spec.maxPages > 0) spec.maxPages else 2000)
        val search = JSONObject()
            .put("text", words.joinToString(" "))
            .put("page", page)
            .put("sort", sortCodes[spec.sort] ?: 0)
            .put("pages", JSONObject().put("range", range))
            .put(
                "tag",
                JSONObject()
                    .put("text", "")
                    .put("type", 1)
                    .put("tags", JSONArray())
                    .put("items", JSONObject().put("included", included).put("excluded", excluded)),
            )
        val j = api("getBook", JSONObject().put("search", search))
        val arr = j.optJSONArray("results") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { listItem(it) }
        // total_count is the number of result pages.
        val totalPages = j.optInt("total_count", 0)
        return ListPage(items, if (items.isNotEmpty() && page + 1 < totalPages) (page + 1).toString() else null)
    }

    private fun listItem(o: JSONObject): Gallery {
        val tagArr = o.optJSONArray("tags") ?: JSONArray()
        val tags = (0 until tagArr.length()).mapNotNull { tagArr.optJSONObject(it) }.mapNotNull { remember(it) }.map { toTag(it) }
        return Gallery(
            sourceId = id,
            id = o.optInt("id").toString(),
            token = o.optString("image_server"),
            title = str(o, "title").ifEmpty { str(o, "alt_title") },
            thumb = o.optString("image_server").let { if (it.isEmpty()) "" else secure(it) + "cover-small.jpg" },
            category = tags.firstOrNull { it.ns == "category" }?.name.orEmpty(),
            language = tags.firstOrNull { it.ns == "language" }?.name.orEmpty(),
            pages = o.optInt("total_page"),
            favorites = o.optInt("total_favorite", -1),
            tags = tags,
        )
    }

    private fun str(o: JSONObject, name: String): String = if (o.isNull(name)) "" else o.optString(name)

    /** Image server base as an https URL ending in a slash. */
    private fun secure(server: String): String {
        val s = when {
            server.startsWith("//") -> "https:$server"
            server.startsWith("http://") -> "https://" + server.removePrefix("http://")
            else -> server
        }
        return if (s.endsWith("/")) s else "$s/"
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/g/${g.id}/"), base)
        val title = doc.selectFirst(".book-title h1")?.text().orEmpty().ifEmpty { g.title }

        val tags = ArrayList<Tag>()
        for (row in doc.select("dl.groups > div")) {
            val label = row.selectFirst("dt")?.text().orEmpty().trim().trimEnd(':').trim().lowercase()
            val ns = nsOfLabel[label] ?: "tag"
            for (a in row.select("dd a[href]")) {
                val value = a.text().trim()
                if (value.isEmpty()) continue
                val tagId = tagHref.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
                val type = typeOfNs.getValue(ns)
                if (tagId != null) known[key(type, value)] = SiteTag(tagId, value, type)
                val tag = Tag(ns, value.lowercase())
                if (tag !in tags) tags += tag
            }
        }

        var server = ""
        var count = 0
        val props = doc.selectFirst("div[data-vue=BookView]")?.attr("data-props").orEmpty()
        if (props.isNotEmpty()) {
            try {
                val o = JSONObject(props)
                server = o.optString("images")
                count = o.optInt("totalPage")
            } catch (_: Exception) {
            }
        }
        if (server.isEmpty() || count <= 0) {
            // The gallery page did not carry the reader data; ask the API for it.
            val o = api("getBookByID", JSONObject().put("id", g.id.toIntOrNull() ?: 0)).optJSONObject("results")
                ?: throw SourceException("Could not read this gallery.")
            server = o.optString("image_server")
            count = o.optInt("total_page")
        }
        if (server.isEmpty() || count <= 0) throw SourceException("Could not read this gallery.")
        server = secure(server)

        val pages = (1..count).map { n -> PageRef(n - 1, "$server$n.jpg", Thumb("${server}preview/${n}t.jpg")) }

        val info = ArrayList<Pair<String, String>>()
        info += "Length" to "$count pages"
        val posted = doc.selectFirst(".facts time")?.text().orEmpty().trim()
        if (posted.isNotEmpty()) info += "Uploaded" to posted
        if (g.favorites >= 0) info += "Favorites" to g.favorites.toString()

        val cover = doc.selectFirst("#cover img")?.attr("src").orEmpty()
        val gallery = g.copy(
            token = server,
            title = title,
            thumb = g.thumb.ifEmpty { if (cover.startsWith("http")) cover else "${server}cover.jpg" },
            category = tags.firstOrNull { it.ns == "category" }?.name ?: g.category,
            language = tags.firstOrNull { it.ns == "language" }?.name ?: g.language,
            pages = count,
            posted = posted,
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            tags = tags,
            pageCount = count,
            chunkSize = count,
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String = page.ref

    override suspend fun suggest(text: String): List<Tag> {
        val typed = Tag.parse(text)
        if (typed.name.length < 2) return emptyList()
        // Without a namespace look among plain tags first, then artists, parodies and characters.
        val types = if (typed.ns in typeOfNs) listOf(typeOfNs.getValue(typed.ns)) else listOf(1, 4, 3, 5)
        for (type in types) {
            val body = JSONObject().put("tag_name", typed.name).put("tag_type", type).put("tag_selected", JSONArray())
            val arr = try {
                api("getTag", body).optJSONArray("results")
            } catch (_: SourceException) {
                null
            }
            if (arr == null) continue
            val found = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { remember(it) }.map { toTag(it) }
            if (found.isNotEmpty()) return found.take(12)
        }
        return emptyList()
    }

    override fun webUrl(g: Gallery) = "$base/g/${g.id}/"
}
