package app.yomu.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * MangaDex through its public API (https://api.mangadex.org/docs/).
 * A title is a folder of chapters: a plain id is a title, an id starting with "c/" is one chapter.
 */
class MangaDexSource : Source {
    override val id = "md"
    override val name = "MangaDex"
    private val api = "https://api.mangadex.org"
    private val pageSize = 24
    private val feedSize = 96

    override val sorts = listOf(
        SortOption("latestUploadedChapter", "Latest updates"),
        SortOption("followedCount", "Most followed"),
        SortOption("rating", "Best rated"),
        SortOption("createdAt", "Recently added"),
        SortOption("relevance", "Best match"),
    )
    override val categories = listOf("Safe", "Suggestive", "Erotica", "Pornographic")

    private val languageCodes = linkedMapOf(
        "english" to listOf("en"),
        "japanese" to listOf("ja"),
        "chinese" to listOf("zh", "zh-hk"),
        "spanish" to listOf("es", "es-la"),
        "french" to listOf("fr"),
        "german" to listOf("de"),
        "russian" to listOf("ru"),
        "korean" to listOf("ko"),
        "portuguese" to listOf("pt-br", "pt"),
        "italian" to listOf("it"),
        "indonesian" to listOf("id"),
        "polish" to listOf("pl"),
        "turkish" to listOf("tr"),
        "vietnamese" to listOf("vi"),
    )
    override val languages = languageCodes.keys.toList()

    @Volatile private var siteTags: Map<Tag, String> = emptyMap()
    private val covers = ConcurrentHashMap<String, String>()
    private val titles = ConcurrentHashMap<String, String>()

    /** Where a chapter's pictures are served from right now. The address is only valid for a few minutes. */
    private class Server(val baseUrl: String, val at: Long)

    private val servers = ConcurrentHashMap<String, Server>()

    private fun languageName(code: String) =
        languageCodes.entries.firstOrNull { code in it.value }?.key ?: code

    private fun HttpUrl.Builder.ratings(spec: SearchSpec?): HttpUrl.Builder {
        for (r in categories) {
            if (spec?.categories == null || r in spec.categories) addQueryParameter("contentRating[]", r.lowercase())
        }
        return this
    }

    private fun text(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("en").takeIf { it.isNotEmpty() }?.let { return it }
        val keys = o.keys()
        return if (keys.hasNext()) o.optString(keys.next()) else ""
    }

    private suspend fun tags(): Map<Tag, String> {
        if (siteTags.isNotEmpty()) return siteTags
        val data = JSONObject(Net.get("$api/manga/tag")).optJSONArray("data") ?: JSONArray()
        val map = LinkedHashMap<Tag, String>()
        for (i in 0 until data.length()) {
            val t = data.getJSONObject(i)
            val a = t.getJSONObject("attributes")
            map[Tag(a.optString("group", "tag"), text(a.optJSONObject("name")).lowercase())] = t.getString("id")
        }
        siteTags = map
        return map
    }

    private suspend fun tagId(t: Tag): String? {
        val all = tags()
        return all[t] ?: all.entries.firstOrNull { it.key.name == t.name }?.value
    }

    private suspend fun authorId(name: String): String? {
        val url = "$api/author".toHttpUrl().newBuilder().addQueryParameter("name", name).addQueryParameter("limit", "1").build()
        return JSONObject(Net.get(url.toString())).optJSONArray("data")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotEmpty() }
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val offset = cursor?.toIntOrNull() ?: 0
        if (spec.parent.isNotEmpty()) return chapters(spec, offset)

        val b = "$api/manga".toHttpUrl().newBuilder()
            .addQueryParameter("limit", pageSize.toString())
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("includes[]", "cover_art")
            .addQueryParameter("hasAvailableChapters", "true")
            .ratings(spec)
        if (spec.text.isNotBlank()) b.addQueryParameter("title", spec.text.trim())
        for (t in spec.include) {
            if (t.ns == "author" || t.ns == "artist") {
                val a = authorId(t.name) ?: throw SourceException("MangaDex does not know the author \"${t.name}\".")
                b.addQueryParameter("authorOrArtist", a)
            } else {
                val tid = tagId(t) ?: throw SourceException("MangaDex has no tag \"${t.name}\".")
                b.addQueryParameter("includedTags[]", tid)
            }
        }
        // Tags from other sites that MangaDex does not have are simply left out of the exclusion.
        for (t in spec.exclude) tagId(t)?.let { b.addQueryParameter("excludedTags[]", it) }
        languageCodes[spec.language]?.forEach { b.addQueryParameter("availableTranslatedLanguage[]", it) }
        val sort = spec.sort.ifEmpty { sorts.first().id }.let { if (it == "relevance" && spec.text.isBlank()) sorts.first().id else it }
        b.addQueryParameter("order[$sort]", "desc")

        val json = JSONObject(Net.get(b.build().toString()))
        val data = json.optJSONArray("data") ?: JSONArray()
        val items = (0 until data.length()).map { title(data.getJSONObject(it)) }
        val total = json.optInt("total", 0)
        val nextOffset = offset + pageSize
        // The API refuses to go past 10000 results.
        val next = if (items.isNotEmpty() && nextOffset < total && nextOffset + pageSize <= 10000) nextOffset.toString() else null
        return ListPage(items, next)
    }

    private fun title(m: JSONObject): Gallery {
        val mid = m.getString("id")
        val a = m.getJSONObject("attributes")
        val rel = m.optJSONArray("relationships") ?: JSONArray()
        var cover = ""
        var author = ""
        for (i in 0 until rel.length()) {
            val r = rel.getJSONObject(i)
            val ra = r.optJSONObject("attributes") ?: continue
            when (r.optString("type")) {
                "cover_art" -> ra.optString("fileName").takeIf { it.isNotEmpty() }?.let {
                    cover = "https://uploads.mangadex.org/covers/$mid/$it.256.jpg"
                }
                "author" -> if (author.isEmpty()) author = ra.optString("name")
            }
        }
        val tagArray = a.optJSONArray("tags") ?: JSONArray()
        val tagList = (0 until tagArray.length()).map {
            val ta = tagArray.getJSONObject(it).getJSONObject("attributes")
            Tag(ta.optString("group", "tag"), text(ta.optJSONObject("name")).lowercase())
        }
        val name = text(a.optJSONObject("title"))
        if (cover.isNotEmpty()) covers[mid] = cover
        titles[mid] = name
        return Gallery(
            sourceId = id,
            id = mid,
            title = name,
            thumb = cover,
            category = a.optString("contentRating").replaceFirstChar { it.uppercase() },
            language = languageName(a.optString("originalLanguage")),
            uploader = author,
            tags = tagList,
        )
    }

    private suspend fun chapters(spec: SearchSpec, offset: Int, limit: Int = feedSize): ListPage {
        val b = "$api/manga/${spec.parent}/feed".toHttpUrl().newBuilder()
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("includes[]", "scanlation_group")
            .addQueryParameter("includeExternalUrl", "0")
            .addQueryParameter("order[volume]", "desc")
            .addQueryParameter("order[chapter]", "desc")
            .ratings(null)
        languageCodes[spec.language]?.forEach { b.addQueryParameter("translatedLanguage[]", it) }
        val json = JSONObject(Net.get(b.build().toString()))
        val data = json.optJSONArray("data") ?: JSONArray()
        val items = ArrayList<Gallery>()
        for (i in 0 until data.length()) {
            val c = data.getJSONObject(i)
            val a = c.getJSONObject("attributes")
            val count = a.optInt("pages", 0)
            if (count <= 0) continue
            var group = ""
            val rel = c.optJSONArray("relationships") ?: JSONArray()
            for (j in 0 until rel.length()) {
                val r = rel.getJSONObject(j)
                if (r.optString("type") == "scanlation_group") group = r.optJSONObject("attributes")?.optString("name").orEmpty()
            }
            items += Gallery(
                sourceId = id,
                id = "c/" + c.getString("id"),
                title = chapterTitle(a, spec.parentTitle.ifEmpty { titles[spec.parent].orEmpty() }),
                thumb = covers[spec.parent].orEmpty(),
                language = languageName(a.optString("translatedLanguage")),
                pages = count,
                posted = a.optString("publishAt").take(10),
                uploader = group,
            )
        }
        val total = json.optInt("total", 0)
        val nextOffset = offset + limit
        return ListPage(items, if (data.length() > 0 && nextOffset < total) nextOffset.toString() else null)
    }

    private fun chapterTitle(a: JSONObject, series: String): String {
        val volume = a.optString("volume").takeIf { it.isNotEmpty() && it != "null" }
        val chapter = a.optString("chapter").takeIf { it.isNotEmpty() && it != "null" }
        val own = a.optString("title").takeIf { it.isNotEmpty() && it != "null" }
        val number = listOfNotNull(volume?.let { "Vol. $it" }, chapter?.let { "Ch. $it" }).joinToString(" ")
        val label = listOfNotNull(number.takeIf { it.isNotEmpty() }, own).joinToString(": ").ifEmpty { "Oneshot" }
        return if (series.isEmpty()) label else "$label · $series"
    }

    override suspend fun detail(g: Gallery): GalleryDetail =
        if (g.id.startsWith("c/")) chapterDetail(g) else titleDetail(g)

    private suspend fun titleDetail(g: Gallery): GalleryDetail {
        val url = "$api/manga/${g.id}".toHttpUrl().newBuilder()
            .addQueryParameter("includes[]", "cover_art")
            .addQueryParameter("includes[]", "author")
            .build()
        val m = JSONObject(Net.get(url.toString())).getJSONObject("data")
        val gallery = title(m)
        val a = m.getJSONObject("attributes")
        val info = ArrayList<Pair<String, String>>()
        if (gallery.uploader.isNotEmpty()) info += "Author" to gallery.uploader
        a.optString("status").takeIf { it.isNotEmpty() && it != "null" }?.let { s -> info += "Status" to s.replaceFirstChar { it.uppercase() } }
        a.optInt("year", 0).takeIf { it > 0 }?.let { info += "Year" to it.toString() }
        if (gallery.category.isNotEmpty()) info += "Rating" to gallery.category
        if (gallery.language.isNotEmpty()) info += "Original language" to gallery.language.replaceFirstChar { it.uppercase() }
        // One chapter is enough to know there is something to open; the full list is loaded by list().
        val some = chapters(SearchSpec(parent = g.id, parentTitle = gallery.title), 0, limit = 5)
        if (some.items.isEmpty()) info += "Chapters" to "None that can be read here"
        return GalleryDetail(
            gallery = gallery,
            altTitle = text(a.optJSONArray("altTitles")?.optJSONObject(0)),
            tags = gallery.tags,
            info = info,
            children = some.items,
        )
    }

    private suspend fun chapterDetail(g: Gallery): GalleryDetail {
        val cid = g.id.removePrefix("c/")
        val home = JSONObject(Net.get("$api/at-home/server/$cid"))
        val base = home.optString("baseUrl")
        val ch = home.optJSONObject("chapter") ?: throw SourceException("MangaDex did not return this chapter's pages.")
        val hash = ch.optString("hash")
        val full = ch.optJSONArray("data") ?: JSONArray()
        val saver = ch.optJSONArray("dataSaver") ?: JSONArray()
        if (base.isEmpty() || full.length() == 0) throw SourceException("This chapter has no pages on MangaDex.")
        servers[cid] = Server(base, System.currentTimeMillis())
        // The ref keeps both file names: the original and the smaller "data saver" copy.
        val pages = (0 until full.length()).map { i ->
            PageRef(i, "$hash/${full.getString(i)}|$hash/${saver.optString(i)}")
        }
        val info = ArrayList<Pair<String, String>>()
        info += "Length" to "${pages.size} pages"
        if (g.uploader.isNotEmpty()) info += "Group" to g.uploader
        if (g.posted.isNotEmpty()) info += "Published" to g.posted
        return GalleryDetail(
            gallery = g.copy(pages = pages.size),
            pageCount = pages.size,
            chunkSize = pages.size,
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        val cid = g.id.removePrefix("c/")
        var server = servers[cid]
        if (server == null || attempt > 0 || System.currentTimeMillis() - server.at > 10 * 60 * 1000) {
            val base = JSONObject(Net.get("$api/at-home/server/$cid")).optString("baseUrl")
            if (base.isEmpty()) throw SourceException("MangaDex did not return a picture server.")
            server = Server(base, System.currentTimeMillis())
            servers[cid] = server
        }
        val full = page.ref.substringBefore('|')
        val saver = page.ref.substringAfter('|')
        return if (attempt % 2 == 1 && saver.substringAfter('/').isNotEmpty()) "${server.baseUrl}/data-saver/$saver"
        else "${server.baseUrl}/data/$full"
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim().lowercase()
        val all = try {
            tags().keys
        } catch (_: Exception) {
            return emptyList()
        }
        return (all.filter { it.name.startsWith(q) } + all.filter { it.name.contains(q) }).distinct().take(12)
    }

    override fun webUrl(g: Gallery) =
        if (g.id.startsWith("c/")) "https://mangadex.org/chapter/${g.id.removePrefix("c/")}" else "https://mangadex.org/title/${g.id}"
}
