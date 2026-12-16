package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * Pururin (https://pururin.me), read from its HTML pages plus its own tag lookup (the one behind its search form).
 * A gallery id is the number in /gallery/<id>. The list cursor is the address of the next page, as the site links it.
 *
 * Tags are searched by their numeric id on this site, so a tag name is first looked up (and remembered).
 */
class PururinSource : Source {
    override val id = "pu"
    override val name = "Pururin"
    private val host = "pururin.me"
    private val base = "https://pururin.me"

    override val sorts = listOf(
        SortOption("newest", "Newest"),
        SortOption("most-popular", "Most popular"),
        SortOption("highest-rated", "Highest rated"),
        SortOption("most-viewed", "Most viewed"),
        SortOption("title", "Title"),
    )
    override val languages = listOf("english", "japanese")
    override val supportsExclude = true

    /** A tag as the site's search form sends it: its id and its label, e.g. "Full Color [Content]". */
    private class TagRef(val id: Int, val label: String)

    /** Known tag ids, by "<site type>:<lowercase name>". */
    private val tagIds = ConcurrentHashMap<String, TagRef>()

    /** Real picture addresses of the gallery read last (gallery id to page number to address). */
    @Volatile private var files: Pair<String, Map<Int, String>>? = null

    private val labelPattern = Regex("^(.*)\\s\\[([^\\]]+)\\]\$")

    private fun key(type: String, name: String) = type + ":" + name.trim().lowercase()

    /** The site calls plain tags "content" and groups "circle". */
    private fun siteType(ns: String) = when (ns) {
        "", "tag", "content" -> "content"
        "group", "circle" -> "circle"
        else -> ns
    }

    private fun nsOf(type: String) = when (type) {
        "content" -> "tag"
        "circle" -> "group"
        else -> type
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val url = cursor?.takeIf { it.toHttpUrlOrNull()?.host == host } ?: firstUrl(spec)
        val doc = Jsoup.parse(Net.get(url), base)
        val items = parseList(doc)
        val next = doc.selectFirst("ul.pagination a[rel=next]")?.absUrl("href").orEmpty()
        return ListPage(items, next.takeIf { it.isNotEmpty() && items.isNotEmpty() })
    }

    private suspend fun firstUrl(spec: SearchSpec): String {
        val sort = spec.sort.takeIf { s -> sorts.any { it.id == s } } ?: "newest"
        val text = spec.text.trim()
        val include = (spec.include + listOfNotNull(spec.language.takeIf { it.isNotEmpty() }?.let { Tag("language", it) })).distinct()
        val exclude = spec.exclude.distinct()
        if (text.isEmpty() && include.isEmpty() && exclude.isEmpty()) return "$base/browse?sort=$sort"
        // Same fields as the site's advanced search form.
        val b = "$base/search".toHttpUrl().newBuilder().addQueryParameter("q", text)
        if (include.isNotEmpty()) b.addQueryParameter("included_tags", tagJson(include))
        if (exclude.isNotEmpty()) b.addQueryParameter("excluded_tags", tagJson(exclude))
        b.addQueryParameter("sort", sort)
        return b.build().toString()
    }

    private suspend fun tagJson(tags: List<Tag>): String {
        val arr = JSONArray()
        for (t in tags) {
            val r = resolve(t)
            arr.put(JSONObject().put("id", r.id).put("name", r.label))
        }
        return arr.toString()
    }

    private suspend fun resolve(t: Tag): TagRef {
        val type = siteType(t.ns)
        val name = t.name.trim().lowercase()
        tagIds[key(type, name)]?.let { return it }
        val found = lookUp(name)
        tagIds[key(type, name)]?.let { return it }
        // Not in that namespace: accept the same name in another one (a typed tag often has no namespace).
        val other = found.firstOrNull { it.name == name }
        if (other != null) tagIds[key(siteType(other.ns), name)]?.let { return it }
        throw SourceException("Pururin has no tag called \"${t.name}\".")
    }

    /** Asks the site's tag lookup and remembers the ids it returns. */
    private suspend fun lookUp(text: String): List<Tag> {
        val body = Net.postJson("$base/api/get/tags/search", JSONObject().put("text", text).toString())
        val arr = try {
            JSONArray(body)
        } catch (e: JSONException) {
            throw SourceException("Pururin's tag lookup gave an unexpected answer.")
        }
        val out = ArrayList<Tag>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tagId = o.optInt("id")
            val label = o.optString("name").trim()
            val m = labelPattern.find(label) ?: continue
            if (tagId <= 0) continue
            val type = m.groupValues[2].trim().lowercase()
            val name = m.groupValues[1].trim().lowercase()
            if (name.isEmpty()) continue
            tagIds[key(type, name)] = TagRef(tagId, label)
            val tag = Tag(nsOf(type), name)
            if (tag !in out) out += tag
        }
        return out
    }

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
        val cards = doc.select("div.row-gallery a.card-gallery[href]").ifEmpty { doc.select("a.card-gallery[href]") }
        for (a in cards) {
            val gid = a.attr("data-gid").ifEmpty { Regex("/gallery/(\\d+)").find(a.attr("href"))?.groupValues?.get(1).orEmpty() }
            if (gid.isEmpty()) continue
            // "<parody> Hentai <category> by <artist>, <language>, <n> Pages"
            val info = a.selectFirst(".info")?.text().orEmpty()
            val parts = info.split(", ")
            // The heading holds the English title, a line break, then the Japanese one.
            val title = a.selectFirst(".title h2")?.textNodes()?.map { it.text().trim() }?.firstOrNull { it.isNotEmpty() }
                .orEmpty().ifEmpty { a.attr("title").trim() }
            val stars = a.select(".rating i")
            val score = stars.count { it.hasClass("full") } + 0.5f * stars.count { it.hasClass("half") }
            out.putIfAbsent(
                gid,
                Gallery(
                    sourceId = id,
                    id = gid,
                    title = title,
                    thumb = imgUrl(a.selectFirst("img.card-img-top") ?: a.selectFirst("img")),
                    category = Regex("Hentai (.+?) by ").find(info)?.groupValues?.get(1).orEmpty(),
                    language = if (parts.size >= 3) parts[parts.size - 2].trim().lowercase() else "",
                    pages = Regex("(\\d+) Pages?").find(info)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                    rating = if (score > 0f) score else -1f,
                ),
            )
        }
        return out.values.toList()
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/gallery/${g.id}"), base)
        val box: Element = doc.selectFirst("div.box-gallery") ?: doc

        // "English title / Japanese title"
        val full = box.selectFirst(".title h1")?.text().orEmpty().trim()
        val cut = full.lastIndexOf(" / ")
        val hasNative = cut > 0 && full.substring(cut + 3).any { it.code > 0x7F }
        val title = if (hasNative) full.substring(0, cut).trim() else full
        val altTitle = if (hasNative) full.substring(cut + 3).trim() else ""

        val tags = ArrayList<Tag>()
        val info = ArrayList<Pair<String, String>>()
        var declared = 0
        var rating = -1f
        for (tr in box.select("table.table-info tr")) {
            val cells = tr.children()
            if (cells.size < 2) continue
            val label = cells[0].text().trim()
            val value = cells[1]
            val links = value.select("a[href*=/browse/tags/]")
            if (links.isNotEmpty()) {
                for (a in links) {
                    val m = Regex("/browse/tags/([a-z_-]+)/(\\d+)").find(a.attr("href")) ?: continue
                    val text = a.text().trim()
                    if (text.isEmpty()) continue
                    val type = m.groupValues[1]
                    val tagId = m.groupValues[2].toIntOrNull() ?: continue
                    tagIds[key(type, text)] = TagRef(tagId, text + " [" + type.replaceFirstChar { it.uppercase() } + "]")
                    val tag = Tag(nsOf(type), text.lowercase())
                    if (tag !in tags) tags += tag
                }
                continue
            }
            when (label) {
                "Pages" -> {
                    declared = value.selectFirst("[itemprop=numberOfPages]")?.text()?.trim()?.toIntOrNull() ?: 0
                    info += "Pages" to value.text().trim()
                }
                "Ratings" -> {
                    val score = value.selectFirst("[itemprop=ratingValue]")?.attr("content")?.toFloatOrNull() ?: 0f
                    if (score > 0f) {
                        rating = score
                        info += "Rating" to (score.toString() + " " + value.selectFirst(".rating-text")?.text().orEmpty()).trim()
                    }
                }
                else -> {
                    val text = value.text().trim()
                    if (label.isNotEmpty() && text.isNotEmpty()) info += label to text
                }
            }
        }

        val cover = imgUrl(box.selectFirst("img.cover"))
        val pages = ArrayList<PageRef>()
        for (a in doc.select("div.gallery-preview a[href*=/read/]")) {
            val th = imgUrl(a.selectFirst("img"))
            if (th.isEmpty()) continue
            pages += PageRef(pages.size, th, Thumb(th))
        }
        if (pages.size < declared && cover.contains('/')) {
            // Thumbnails missing from the page: they sit next to the cover as 1t.jpg, 2t.jpg, ...
            val dir = cover.substringBeforeLast('/')
            for (i in pages.size until declared) {
                val th = "$dir/${i + 1}t.jpg"
                pages += PageRef(i, th, Thumb(th))
            }
        }

        val gallery = g.copy(
            title = title.ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { cover },
            category = tags.firstOrNull { it.ns == "category" }?.name.orEmpty().ifEmpty { g.category },
            language = tags.firstOrNull { it.ns == "language" }?.name.orEmpty().ifEmpty { g.language },
            pages = pages.size,
            rating = if (rating > 0f) rating else g.rating,
            uploader = info.firstOrNull { it.first == "Uploader" }?.second.orEmpty(),
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            altTitle = altTitle,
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
        // Thumbnails are always jpg but the picture can be another format: the reader page lists the real file names.
        val pageNo = page.index + 1
        val cached = files?.takeIf { it.first == g.id }?.second
        val known: Map<Int, String> =
            if (cached != null && cached[pageNo] != null) cached else readerFiles(g.id, pageNo).also { files = g.id to it }
        return known[pageNo] ?: throw SourceException("Pururin did not show this page.")
    }

    private suspend fun readerFiles(gid: String, pageNo: Int): Map<Int, String> {
        // The last part of the address is the title, which the site does not check.
        val doc = Jsoup.parse(Net.get("$base/read/$gid/${pageNo.toString().padStart(2, '0')}/x"), base)
        val out = HashMap<Int, String>()
        val viewer = doc.selectFirst(".img-viewer[data-img]")
        if (viewer != null) {
            val server = viewer.attr("data-svr").trimEnd('/').ifEmpty { "https://i.pururin.me" }
            try {
                val j = JSONObject(viewer.attr("data-img"))
                val dir = j.optString("directory").trim('/')
                val arr = j.optJSONArray("images") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val n = o.optInt("page")
                    val file = o.optString("filename")
                    if (n > 0 && file.isNotEmpty() && dir.isNotEmpty()) out[n] = abs("$server/$dir/$file")
                }
            } catch (_: JSONException) {
                // Fall through to the picture shown on the page.
            }
        }
        if (out[pageNo] == null) {
            val shown = doc.select("img.img-fluid[src]").map { imgUrl(it) }.firstOrNull { Regex("/\\d+\\.\\w+$").containsMatchIn(it) }
            if (shown != null) out[pageNo] = shown
        }
        return out
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.substringAfter(':').trim()
        if (q.length < 2) return emptyList()
        return try {
            lookUp(q).take(15)
        } catch (_: SourceException) {
            emptyList()
        }
    }

    override fun webUrl(g: Gallery) = "$base/gallery/${g.id}"
}
