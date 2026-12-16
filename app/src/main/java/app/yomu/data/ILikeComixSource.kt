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
 * ilikecomix.com: a WordPress site, read through its public REST API (/wp-json/wp/v2).
 * Listings, search and tag filters are API queries; the pages of a comic come from the gallery markup of its post.
 * A gallery id is the WordPress post number; the token keeps the post's address for "open in browser".
 */
class ILikeComixSource : Source {
    override val id = "ilc"
    override val name = "ILikeComix"
    private val base = "https://ilikecomix.com"
    private val api = "$base/wp-json/wp/v2"
    private val perPage = 24

    /** Tag namespace to the site's REST collection, which is also the name of the posts filter for it. */
    private val collections = mapOf(
        "tag" to "tags",
        "category" to "categories",
        "artist" to "wp-manga-artists",
        "character" to "wp-manga-characters",
        "parody" to "wp-manga-series",
        "group" to "wp-manga-groups",
        "language" to "wp-manga-languages",
    )

    /** WordPress taxonomy name to tag namespace. */
    private val namespaces = mapOf(
        "post_tag" to "tag",
        "category" to "category",
        "wp-manga-artists" to "artist",
        "wp-manga-characters" to "character",
        "wp-manga-series" to "parody",
        "wp-manga-groups" to "group",
        "wp-manga-languages" to "language",
    )

    override val sorts = listOf(
        SortOption("date", "Newest"),
        SortOption("modified", "Recently updated"),
        SortOption("title", "A to Z"),
    )
    override val supportsExclude = true
    override val coverRatio = 0.66f

    /** "collection:name" to term id, filled as terms are looked up or seen. */
    private val ids = ConcurrentHashMap<String, Int>()

    /** Names the site does not have, so that they are not asked for again and again. */
    private val missing = ConcurrentHashMap<String, Boolean>()

    private class Answer(val body: String, val totalPages: Int)

    private fun collection(t: Tag) = collections[t.ns] ?: "tags"

    private fun idKey(t: Tag) = collection(t) + ":" + t.name.trim().lowercase()

    private fun slugify(name: String) = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun abs(u: String): String {
        val s = u.trim()
        return when {
            s.isEmpty() || s.startsWith("data:") -> ""
            s.startsWith("https://") -> s
            s.startsWith("http://") -> "https://" + s.substring(7)
            s.startsWith("//") -> "https:$s"
            s.startsWith("/") -> base + s
            else -> "$base/$s"
        }
    }

    private fun imgUrl(img: Element?): String {
        if (img == null) return ""
        for (attr in listOf("data-src", "data-lazy-src", "data-original", "src")) {
            val v = abs(img.attr(attr))
            if (v.isNotEmpty()) return v
        }
        val set = img.attr("data-srcset").ifEmpty { img.attr("srcset") }
        return abs(set.split(',').firstOrNull().orEmpty().trim().substringBefore(' '))
    }

    private fun plain(html: String) = Jsoup.parse(html).text().trim()

    /** Like Net.get, but also reports the X-WP-TotalPages header of a listing. */
    private suspend fun fetch(url: String): Answer = withContext(Dispatchers.IO) {
        try {
            Net.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw SourceException(
                        when (resp.code) {
                            429 -> "Too many requests. Wait a minute and try again."
                            403 -> "$name refused the request (403)."
                            404 -> "Not found (404). It may have been removed."
                            else -> "$name answered with error ${resp.code}."
                        }
                    )
                }
                Answer(body, resp.header("X-WP-TotalPages")?.toIntOrNull() ?: 0)
            }
        } catch (e: IOException) {
            throw SourceException("Network error: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun array(body: String): JSONArray = try {
        JSONArray(body)
    } catch (_: JSONException) {
        throw SourceException("$name sent an answer that could not be read.")
    }

    private suspend fun termQuery(collection: String, param: String, value: String, limit: Int): JSONArray {
        val url = "$api/$collection".toHttpUrl().newBuilder()
            .addQueryParameter(param, value)
            .addQueryParameter("per_page", limit.toString())
            .addQueryParameter("orderby", "count")
            .addQueryParameter("order", "desc")
            .addQueryParameter("_fields", "id,name,slug,count")
            .build().toString()
        return array(Net.get(url))
    }

    /**
     * Finds the term ids of [tags] and keeps them in [ids]. One request per collection asks for all of them by slug;
     * with [thorough], a name that is still unknown is then searched for (one request each).
     */
    private suspend fun resolve(tags: List<Tag>, thorough: Boolean) {
        val todo = tags.filter { it.name.isNotBlank() && ids[idKey(it)] == null }.distinctBy { idKey(it) }
        for ((col, list) in todo.groupBy { collection(it) }) {
            val bySlug = HashMap<String, Tag>()
            for (t in list) {
                val slug = slugify(t.name)
                if (slug.isNotEmpty() && missing[idKey(t)] == null) bySlug[slug] = t
            }
            if (bySlug.isNotEmpty()) {
                val arr = termQuery(col, "slug", bySlug.keys.joinToString(","), 100)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val termId = o.optInt("id", 0)
                    if (termId <= 0) continue
                    ids[col + ":" + plain(o.optString("name")).lowercase()] = termId
                    bySlug[o.optString("slug")]?.let { ids[idKey(it)] = termId }
                }
            }
            for (t in list) {
                if (ids[idKey(t)] != null) continue
                // missing = false: only the slug was tried so far; true: the name search found nothing either.
                if (thorough && missing[idKey(t)] != true) {
                    val wanted = t.name.trim().lowercase()
                    val arr = termQuery(col, "search", t.name.trim(), 20)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        if (plain(o.optString("name")).lowercase() == wanted && o.optInt("id", 0) > 0) {
                            ids[idKey(t)] = o.optInt("id")
                            break
                        }
                    }
                }
                if (ids[idKey(t)] == null) missing[idKey(t)] = thorough || missing[idKey(t)] == true
            }
        }
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        resolve(spec.include, true)
        try {
            resolve(spec.exclude, false)
        } catch (_: SourceException) {
            // Excluding is best effort; the listing itself still works.
        }
        var words = spec.text.trim()
        val include = LinkedHashMap<String, MutableList<Int>>()
        for (t in spec.include) {
            val termId = ids[idKey(t)]
            if (termId != null) include.getOrPut(collection(t)) { ArrayList() }.add(termId)
            // A tag the site does not have is at least looked for as words.
            else words = (words + " " + t.name.trim()).trim()
        }
        val exclude = LinkedHashMap<String, MutableList<Int>>()
        for (t in spec.exclude) {
            val termId = ids[idKey(t)] ?: continue
            exclude.getOrPut(collection(t)) { ArrayList() }.add(termId)
        }
        val b = "$api/posts".toHttpUrl().newBuilder()
            .addQueryParameter("per_page", perPage.toString())
            .addQueryParameter("page", page.toString())
            .addQueryParameter("_embed", "wp:featuredmedia")
            .addQueryParameter("_fields", "id,slug,link,title,date,featured_media,_links,_embedded")
        when (spec.sort) {
            "title" -> b.addQueryParameter("orderby", "title").addQueryParameter("order", "asc")
            "modified" -> b.addQueryParameter("orderby", "modified").addQueryParameter("order", "desc")
            else -> b.addQueryParameter("orderby", "date").addQueryParameter("order", "desc")
        }
        for ((col, termIds) in include) {
            if (termIds.size == 1) {
                b.addQueryParameter(col, termIds[0].toString())
            } else {
                // Several tags of one kind must all be present, not just any of them.
                b.addQueryParameter(col + "[terms]", termIds.joinToString(","))
                b.addQueryParameter(col + "[operator]", "AND")
            }
        }
        for ((col, termIds) in exclude) b.addQueryParameter(col + "_exclude", termIds.joinToString(","))
        if (words.isNotEmpty()) b.addQueryParameter("search", words)
        val answer = fetch(b.build().toString())
        val arr = array(answer.body)
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { listItem(it) }
        val more = if (answer.totalPages > 0) page < answer.totalPages else arr.length() >= perPage
        return ListPage(items, if (arr.length() > 0 && more) (page + 1).toString() else null)
    }

    private fun listItem(o: JSONObject): Gallery? {
        val postId = o.optInt("id", 0)
        if (postId <= 0) return null
        return Gallery(
            sourceId = id,
            id = postId.toString(),
            token = o.optString("link"),
            title = plain(o.optJSONObject("title")?.optString("rendered").orEmpty()),
            thumb = cover(o),
            posted = o.optString("date").take(10),
        )
    }

    /** The featured picture, in the size nearest to what a cover needs. */
    private fun cover(o: JSONObject): String {
        val media = o.optJSONObject("_embedded")?.optJSONArray("wp:featuredmedia")?.optJSONObject(0) ?: return ""
        val sizes = media.optJSONObject("media_details")?.optJSONObject("sizes")
        var best = ""
        var bestDistance = Int.MAX_VALUE
        if (sizes != null) {
            for (k in sizes.keys()) {
                val size = sizes.optJSONObject(k) ?: continue
                val w = size.optInt("width", 0)
                val url = size.optString("source_url")
                if (w < 200 || url.isEmpty()) continue
                val distance = Math.abs(w - 400)
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = url
                }
            }
        }
        return abs(best.ifEmpty { media.optString("source_url") })
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val url = "$api/posts/${g.id}".toHttpUrl().newBuilder()
            .addQueryParameter("_embed", "wp:term")
            .addQueryParameter("_fields", "id,slug,link,title,date,modified,content,_links,_embedded")
            .build().toString()
        val o = try {
            JSONObject(Net.get(url))
        } catch (_: JSONException) {
            throw SourceException("$name sent an answer that could not be read.")
        }
        val tags = ArrayList<Tag>()
        val groups = o.optJSONObject("_embedded")?.optJSONArray("wp:term") ?: JSONArray()
        for (i in 0 until groups.length()) {
            val group = groups.optJSONArray(i) ?: continue
            for (j in 0 until group.length()) {
                val term = group.optJSONObject(j) ?: continue
                val ns = namespaces[term.optString("taxonomy")] ?: continue
                val label = plain(term.optString("name")).lowercase()
                if (label.isEmpty()) continue
                val tag = Tag(ns, label)
                if (tag !in tags) tags += tag
                term.optInt("id", 0).takeIf { it > 0 }?.let { ids[idKey(tag)] = it }
            }
        }
        val link = o.optString("link").ifEmpty { webUrl(g) }
        // Some posts carry their gallery in the API answer; for the others it is only on the post's own page.
        var pages = galleryPages(Jsoup.parse(o.optJSONObject("content")?.optString("rendered").orEmpty(), base))
        if (pages.isEmpty()) pages = galleryPages(Jsoup.parse(Net.get(link), base))
        if (pages.isEmpty()) throw SourceException("No pages were found for this post on $name.")
        val posted = o.optString("date").take(10)
        val modified = o.optString("modified").take(10)
        val info = ArrayList<Pair<String, String>>()
        info += "Length" to "${pages.size} pages"
        if (posted.isNotEmpty()) info += "Uploaded" to posted
        if (modified.isNotEmpty() && modified != posted) info += "Updated" to modified
        val gallery = g.copy(
            token = link,
            title = plain(o.optJSONObject("title")?.optString("rendered").orEmpty()).ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { pages.first().thumb?.url.orEmpty() },
            category = tags.firstOrNull { it.ns == "category" }?.name.orEmpty().ifEmpty { g.category },
            language = tags.firstOrNull { it.ns == "language" }?.name.orEmpty().ifEmpty { g.language },
            pages = pages.size,
            posted = posted.ifEmpty { g.posted },
            uploader = tags.firstOrNull { it.ns == "artist" }?.name.orEmpty().ifEmpty { g.uploader },
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            tags = tags,
            pageCount = pages.size,
            chunkSize = pages.size,
            firstPages = pages,
            info = info,
        )
    }

    /** The pictures of a post: every gallery entry links the full image and wraps a small preview of it. */
    private fun galleryPages(doc: Document): List<PageRef> {
        val pages = ArrayList<PageRef>()
        val seen = HashSet<String>()
        for (a in doc.select("a[itemprop=contentUrl][href]")) {
            val full = abs(a.attr("href"))
            if (full.isEmpty() || !seen.add(full)) continue
            val w = a.attr("data-pswp-width").trim().toIntOrNull() ?: 0
            val h = a.attr("data-pswp-height").trim().toIntOrNull() ?: 0
            val img = a.selectFirst("img")
            val th = imgUrl(img)
            pages += PageRef(
                index = pages.size,
                ref = full,
                thumb = if (th.isNotEmpty()) Thumb(th, w = img?.attr("width")?.toIntOrNull() ?: 0, h = img?.attr("height")?.toIntOrNull() ?: 0) else null,
                ratio = if (w > 0 && h > 0) w.toFloat() / h else 0f,
            )
        }
        return pages
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String = page.ref

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim()
        if (q.length < 2) return emptyList()
        val out = LinkedHashSet<Tag>()
        out += suggestFrom("tag", q, 10)
        if (q.length >= 3) out += suggestFrom("artist", q, 4)
        return out.take(12)
    }

    private suspend fun suggestFrom(ns: String, q: String, limit: Int): List<Tag> {
        val col = collections[ns] ?: return emptyList()
        val arr = try {
            termQuery(col, "search", q, limit)
        } catch (_: SourceException) {
            return emptyList()
        }
        val out = ArrayList<Tag>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val label = plain(o.optString("name")).lowercase()
            if (label.isEmpty()) continue
            o.optInt("id", 0).takeIf { it > 0 }?.let { ids[col + ":" + label] = it }
            out += Tag(ns, label)
        }
        return out
    }

    override fun webUrl(g: Gallery) = if (g.token.startsWith("https://")) g.token else "$base/?p=${g.id}"
}
