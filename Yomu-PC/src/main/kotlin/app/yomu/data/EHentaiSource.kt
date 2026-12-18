package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

class EHentaiSource : Source {
    override val id = "eh"
    override val name = "E-Hentai"
    private val base = "https://e-hentai.org"

    override val sorts = listOf(
        SortOption("new", "Newest"),
        SortOption("popular", "Popular now", usesQuery = false),
        SortOption("top15", "Top: yesterday", usesQuery = false),
        SortOption("top13", "Top: past month", usesQuery = false),
        SortOption("top12", "Top: past year", usesQuery = false),
        SortOption("top11", "Top: all time", usesQuery = false),
    )

    private val categoryBits = linkedMapOf(
        "Doujinshi" to 2, "Manga" to 4, "Artist CG" to 8, "Game CG" to 16, "Western" to 512,
        "Non-H" to 256, "Image Set" to 32, "Cosplay" to 64, "Asian Porn" to 128, "Misc" to 1,
    )
    override val categories = categoryBits.keys.toList()
    override val languages = listOf(
        "english", "chinese", "korean", "spanish", "french", "german", "russian", "portuguese", "italian", "thai", "vietnamese",
    )
    override val supportsMinRating = true
    override val supportsPageRange = true

    /** Per page: the "try another server" tokens collected so far, as a query string. */
    private val reloadTokens = ConcurrentHashMap<String, String>()

    private fun term(t: Tag): String {
        val ns = if (t.ns == "tag" || t.ns == "category") "" else t.ns
        val quoted = "\"${t.name}$\""
        return if (ns.isEmpty()) quoted else "$ns:$quoted"
    }

    private fun buildQuery(spec: SearchSpec): String {
        val parts = ArrayList<String>()
        if (spec.text.isNotBlank()) parts += spec.text.trim()
        spec.include.forEach { parts += term(it) }
        spec.exclude.forEach { parts += "-" + term(it) }
        if (spec.language.isNotEmpty()) parts += "language:\"${spec.language}$\""
        return parts.joinToString(" ")
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val sort = spec.sort.ifEmpty { "new" }
        if (sort == "popular") {
            return ListPage(parseList(Jsoup.parse(Net.get("$base/popular"), base)), null)
        }
        if (sort.startsWith("top")) {
            val p = cursor?.toIntOrNull() ?: 0
            val items = parseList(Jsoup.parse(Net.get("$base/toplist.php?tl=${sort.removePrefix("top")}&p=$p"), base))
            return ListPage(items, if (p < 3 && items.isNotEmpty()) (p + 1).toString() else null)
        }
        val b = "$base/".toHttpUrl().newBuilder()
        val q = buildQuery(spec)
        if (q.isNotEmpty()) b.addQueryParameter("f_search", q)
        spec.categories?.let { selected ->
            val excluded = categoryBits.filterKeys { it !in selected }.values.sum()
            if (excluded != 0) b.addQueryParameter("f_cats", excluded.toString())
        }
        if (spec.minRating > 1 || spec.minPages > 0 || spec.maxPages > 0) {
            b.addQueryParameter("advsearch", "1")
            if (spec.minRating > 1) b.addQueryParameter("f_srdd", spec.minRating.coerceIn(2, 5).toString())
            if (spec.minPages > 0) b.addQueryParameter("f_spf", spec.minPages.toString())
            if (spec.maxPages > 0) b.addQueryParameter("f_spt", spec.maxPages.toString())
        }
        if (!cursor.isNullOrEmpty()) b.addQueryParameter("next", cursor)
        val html = Net.get(b.build().toString())
        val doc = Jsoup.parse(html, base)
        val items = parseList(doc)
        if (items.isEmpty()) checkBlocked(html)
        val next = doc.selectFirst("a#unext")?.attr("href")
            ?.let { Regex("[?&]next=([0-9-]+)").find(it)?.groupValues?.get(1) }
        return ListPage(items, next)
    }

    private fun checkBlocked(html: String) {
        if (html.contains("temporarily banned", ignoreCase = true)) {
            throw SourceException(Jsoup.parse(html).text().take(240))
        }
    }

    private fun parseList(doc: Document): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (link in doc.select(".glink")) {
            val row = link.parents().firstOrNull { it.tagName() == "tr" && it.parent()?.parent()?.hasClass("itg") == true }
                ?: link.closest(".gl1t") ?: continue
            val href = row.selectFirst("a[href*=/g/]")?.attr("href") ?: continue
            val m = Regex("/g/(\\d+)/([0-9a-f]+)").find(href) ?: continue
            val img = row.selectFirst("img")
            val thumb = img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() }
            val tags = row.select(".gt, .gtl").mapNotNull { el ->
                el.attr("title").takeIf { it.isNotBlank() }?.let { Tag.parse(it) }
            }
            val language = tags.firstOrNull { it.ns == "language" && it.name != "translated" && it.name != "rewrite" }?.name.orEmpty()
            val g = Gallery(
                sourceId = id,
                id = m.groupValues[1],
                token = m.groupValues[2],
                title = link.text(),
                thumb = thumb,
                category = row.selectFirst(".cn, .cs")?.text().orEmpty(),
                language = language,
                pages = Regex("(\\d+) pages?").find(row.text())?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                rating = rating(row.selectFirst(".ir")?.attr("style")),
                posted = row.selectFirst("[id^=posted_]")?.text().orEmpty(),
                uploader = row.selectFirst("a[href*=/uploader/]")?.text().orEmpty(),
                tags = tags,
            )
            out.putIfAbsent(g.id, g)
        }
        return out.values.toList()
    }

    /** The star sprite encodes the rating in its background offset. */
    private fun rating(style: String?): Float {
        val m = Regex("background-position:\\s*(-?\\d+)px\\s+(-?\\d+)px").find(style ?: return -1f) ?: return -1f
        var r = 5f + m.groupValues[1].toInt() / 16f
        if (m.groupValues[2].toInt() <= -21) r -= 0.5f
        return r.coerceIn(0f, 5f)
    }

    private fun galleryUrl(g: Gallery) = "$base/g/${g.id}/${g.token}/"

    override suspend fun detail(g: Gallery): GalleryDetail {
        var html = Net.get(galleryUrl(g))
        var doc = Jsoup.parse(html, base)
        if (doc.selectFirst("#gn") == null && html.contains("Content Warning")) {
            html = Net.get(galleryUrl(g) + "?nw=session")
            doc = Jsoup.parse(html, base)
        }
        if (doc.selectFirst("#gn") == null) {
            checkBlocked(html)
            throw SourceException(doc.selectFirst(".d p")?.text() ?: "This gallery is not available.")
        }
        val rows = doc.select("#gdd tr").map {
            it.selectFirst(".gdt1")?.text().orEmpty().trimEnd(':') to it.selectFirst(".gdt2")?.text().orEmpty().trim()
        }
        val rowMap = rows.toMap()
        val tags = ArrayList<Tag>()
        for (tr in doc.select("#taglist tr")) {
            val ns = tr.selectFirst("td.tc")?.text().orEmpty().trimEnd(':')
            tr.select("div a").forEach { tags += Tag(ns, it.text()) }
        }
        val pageCount = Regex("(\\d+)").find(rowMap["Length"].orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: g.pages
        val first = parsePages(doc)
        val cover = doc.selectFirst("#gd1 div")?.attr("style")?.let { Regex("url\\(([^)]+)\\)").find(it)?.groupValues?.get(1) }
        val avg = doc.selectFirst("#rating_label")?.text()?.let { Regex("([0-9.]+)").find(it)?.groupValues?.get(1)?.toFloatOrNull() }
        val uploader = doc.selectFirst("#gdn a")?.text().orEmpty()
        val language = rowMap["Language"].orEmpty().replace("TR", "").trim()
        val info = ArrayList<Pair<String, String>>()
        if (uploader.isNotEmpty()) info += "Uploader" to uploader
        for (k in listOf("Posted", "Language", "File Size", "Length", "Favorited")) rowMap[k]?.takeIf { it.isNotEmpty() }?.let {
            // The site marks translations with a bare "TR" badge.
            info += k to if (k == "Language") it.replace(Regex("\\s+TR$"), " (translated)") else it
        }
        doc.selectFirst("#rating_count")?.text()?.takeIf { it.isNotEmpty() }?.let { info += "Ratings" to it }
        val gallery = g.copy(
            title = doc.selectFirst("#gn")?.text().orEmpty().ifEmpty { g.title },
            thumb = cover ?: g.thumb,
            category = doc.selectFirst("#gdc")?.text().orEmpty().ifEmpty { g.category },
            language = language.lowercase().ifEmpty { g.language },
            pages = pageCount,
            rating = avg ?: g.rating,
            posted = rowMap["Posted"].orEmpty().ifEmpty { g.posted },
            uploader = uploader.ifEmpty { g.uploader },
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            altTitle = doc.selectFirst("#gj")?.text().orEmpty(),
            tags = tags,
            pageCount = pageCount,
            chunkSize = if (first.size >= pageCount) pageCount.coerceAtLeast(1) else first.size.coerceAtLeast(1),
            firstPages = first,
            info = info,
        )
    }

    private val thumbStyle = Regex("width:(\\d+)px;\\s*height:(\\d+)px;.*?url\\(([^)]+)\\)\\s*(-?\\d+)(?:px)?")

    private fun parsePages(doc: Document): List<PageRef> {
        class Raw(val index: Int, val href: String, val url: String, val x: Int, val w: Int, val h: Int)
        val raws = ArrayList<Raw>()
        for (a in doc.select("#gdt a[href*=/s/]")) {
            val href = a.attr("href")
            val index = (Regex("-(\\d+)$").find(href)?.groupValues?.get(1)?.toIntOrNull() ?: continue) - 1
            val m = a.selectFirst("div[style]")?.attr("style")?.let { thumbStyle.find(it) }
            if (m != null) {
                raws += Raw(index, href, m.groupValues[3], kotlin.math.abs(m.groupValues[4].toInt()), m.groupValues[1].toInt(), m.groupValues[2].toInt())
            } else {
                val img: Element? = a.selectFirst("img")
                raws += Raw(index, href, img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() }, 0, 0, 0)
            }
        }
        val sheetW = raws.groupBy { it.url }.mapValues { e -> e.value.maxOf { it.x + it.w } }
        val sheetH = raws.groupBy { it.url }.mapValues { e -> e.value.maxOf { it.h } }
        return raws.map { r ->
            val thumb = when {
                r.url.isEmpty() -> null
                r.w > 0 -> Thumb(r.url, r.x, r.w, r.h, sheetW[r.url] ?: 0, sheetH[r.url] ?: 0)
                else -> Thumb(r.url)
            }
            PageRef(r.index, r.href, thumb, thumb?.ratio ?: 0f)
        }
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> {
        val html = Net.get(galleryUrl(g) + "?p=$chunk")
        val list = parsePages(Jsoup.parse(html, base))
        if (list.isEmpty()) checkBlocked(html)
        return list
    }

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        val tokens = if (attempt > 0) reloadTokens[page.ref].orEmpty() else ""
        val html = Net.get(if (tokens.isEmpty()) page.ref else "${page.ref}?$tokens")
        val src = Jsoup.parse(html, base).selectFirst("img#img")?.attr("src")
        if (src.isNullOrEmpty()) {
            checkBlocked(html)
            throw SourceException("Could not find the image on the page.")
        }
        Regex("nl\\('([^']+)'\\)").find(html)?.groupValues?.get(1)?.let { tok ->
            reloadTokens[page.ref] = if (tokens.isEmpty()) "nl=$tok" else "$tokens&nl=$tok"
        }
        if (src.contains("/509") && src.endsWith(".gif")) {
            throw SourceException("E-Hentai's image limit for your connection is used up. It refills over time, try again later.")
        }
        return src
    }

    override suspend fun suggest(text: String): List<Tag> {
        if (text.length < 2) return emptyList()
        val body = JSONObject().put("method", "tagsuggest").put("text", text).toString()
        val tags = JSONObject(Net.postJson("https://api.e-hentai.org/api.php", body)).optJSONObject("tags") ?: return emptyList()
        val out = ArrayList<Tag>()
        for (k in tags.keys()) {
            val t = tags.optJSONObject(k) ?: continue
            out += Tag(t.optString("ns"), t.optString("tn"))
        }
        return out
    }

    override fun webUrl(g: Gallery) = galleryUrl(g)
}
