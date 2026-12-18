package app.yomu.data

import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * doujin.sexy: server-rendered pages. A gallery id is its path, "<parody>/<title-slug>".
 * The gallery page shows thumbnails for the first pages only; every picture has its own reader page
 * (/<id>/read/<n>), which also names the next few pictures, so those are remembered to save requests.
 */
class DoujinSexySource : Source {
    override val id = "ds"
    override val name = "Doujin.sexy"
    private val base = "https://doujin.sexy"

    override val sorts = listOf(
        SortOption("new", "Newest"),
        SortOption("popular", "Popular"),
        SortOption("viewed", "Most viewed"),
        SortOption("top-rated", "Top rated"),
        SortOption("title", "A to Z"),
    )
    override val languages = listOf("english", "japanese", "chinese", "korean", "spanish", "french", "german", "russian")
    override val supportsExclude = false

    private val listingSections = setOf("tag", "parody", "artist", "character", "language")
    private val pageParam = Regex("[?&]page=(\\d+)")
    private val readHref = Regex("/read/(\\d+)/?$")
    private val preloadBlock = Regex("preload\\\\?\":\\s*\\[(.*?)]")
    private val urlInText = Regex("https?://[^\"\\\\\\s]+")

    /** "ns:name" to the slug the site uses for that tag (some carry a number in front, like "1-..."). */
    private val slugs = ConcurrentHashMap<String, String>()
    @Volatile private var popularTagsLoaded = false

    /** "galleryId#page" to full picture URL. */
    private val pictures = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 800
    }

    private fun key(ns: String, name: String) = "$ns:${name.trim().lowercase()}"

    private fun slugify(s: String) = s.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun nsOf(t: Tag) = if (t.ns in listingSections) t.ns else "tag"

    private fun tagPath(t: Tag): String {
        val ns = nsOf(t)
        val slug = slugs[key(ns, t.name)] ?: slugify(t.name)
        if (slug.isEmpty()) throw SourceException("Doujin.sexy cannot browse the tag \"${t.name}\".")
        return "/$ns/$slug"
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val sort = spec.sort.ifEmpty { "new" }
        val text = spec.text.trim()
        val tag = spec.include.firstOrNull()
        val url = if (text.isNotEmpty()) {
            "$base/search".toHttpUrl().newBuilder()
                .addQueryParameter("query", text)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
        } else {
            val path = when {
                tag != null -> tagPath(tag)
                spec.language.isNotEmpty() -> "/language/${slugify(spec.language)}"
                else -> ""
            }
            if (path.isEmpty() && sort != "new") {
                throw SourceException("Doujin.sexy can only sort inside a tag or a language. Pick one in Filters, or use Newest.")
            }
            val params = ArrayList<String>()
            if (page > 1) params += "page=$page"
            if (path.isNotEmpty() && sort != "new") params += "sort=$sort"
            base + path.ifEmpty { "/" } + (if (params.isEmpty()) "" else "?" + params.joinToString("&"))
        }
        val doc = Jsoup.parse(Net.get(url), base)
        // The first row is the listing itself; the home page has "popular" rows after it.
        val items = parseCards(doc.selectFirst("main section.row") ?: doc)
        return ListPage(items, if (items.isNotEmpty() && hasPage(doc, page + 1)) (page + 1).toString() else null)
    }

    private fun hasPage(doc: Document, wanted: Int): Boolean =
        doc.select("div.pagination a[href]").any { a ->
            val n = pageParam.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
            n != null && n >= wanted
        }

    private fun parseCards(scope: Element): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (card in scope.select("article.doujin-container")) {
            val a = card.selectFirst("a.with-fade[href]") ?: card.selectFirst("h2.title a[href]") ?: continue
            val path = a.attr("href").substringBefore('?').substringBefore('#').trim('/')
            // Galleries live at /<parody>/<slug>; anything else in a card (a tag, a parody) is not one.
            if (path.count { it == '/' } != 1 || path.substringBefore('/') in listingSections) continue
            val img = card.selectFirst("img")
            val src = img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() }
            out.putIfAbsent(
                path,
                Gallery(
                    sourceId = id,
                    id = path,
                    title = card.selectFirst("h2.title")?.text().orEmpty().ifEmpty { img?.attr("alt").orEmpty() },
                    thumb = absolute(src),
                    category = card.selectFirst("header a")?.text().orEmpty(),
                    language = card.selectFirst("a[href^=/language/]")?.attr("href")?.trim('/')?.substringAfterLast('/').orEmpty(),
                    pages = card.selectFirst(".info .text-right")?.text()?.filter { it.isDigit() }?.toIntOrNull() ?: 0,
                ),
            )
        }
        return out.values.toList()
    }

    private fun absolute(src: String) = when {
        src.isEmpty() || src.startsWith("data:") -> ""
        src.startsWith("http://") -> "https://" + src.removePrefix("http://")
        src.startsWith("http") -> src
        src.startsWith("//") -> "https:$src"
        src.startsWith("/") -> base + src
        else -> "$base/$src"
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/${g.id}"), base)
        val panel = doc.selectFirst("section.panel.info") ?: throw SourceException("Could not read this gallery page.")
        val title = panel.selectFirst("h1")?.text().orEmpty().ifEmpty { g.title }

        val tags = ArrayList<Tag>()
        val info = ArrayList<Pair<String, String>>()
        var count = 0
        var posted = ""
        for (b in panel.select("b")) {
            val label = b.text().trim().trimEnd(':').trim()
            val row = b.parent() ?: continue
            val links = row.select("a.tag-link[href]")
            if (links.isNotEmpty()) {
                for (a in links) {
                    val parts = a.attr("href").trim('/').split('/')
                    val value = a.text().trim().lowercase()
                    if (parts.size != 2 || value.isEmpty()) continue
                    val tag = Tag(parts[0], value)
                    slugs[key(tag.ns, tag.name)] = parts[1]
                    if (tag !in tags) tags += tag
                }
                continue
            }
            val value = row.ownText().trim()
            if (label.isEmpty() || value.isEmpty()) continue
            when (label.lowercase()) {
                "pages" -> count = value.filter { it.isDigit() }.toIntOrNull() ?: 0
                "uploaded" -> {
                    posted = value
                    info += "Uploaded" to value
                }
                else -> info += label to value
            }
        }

        // Thumbnails are shown for the first pages only. A full picture has the thumbnail's name without "small_thumb_".
        val thumbs = HashMap<Int, String>()
        for (a in doc.select("div.previews a[href]")) {
            val n = readHref.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val img = a.selectFirst("img") ?: continue
            val src = absolute(img.attr("data-src").ifEmpty { img.attr("src") })
            if (src.isNotEmpty()) thumbs.putIfAbsent(n, src)
        }
        if (count == 0) count = thumbs.keys.maxOrNull() ?: 0
        val pages = (1..count).map { n ->
            val th = thumbs[n]
            val full = th?.takeIf { it.contains("/small_thumb_") }?.replace("/small_thumb_", "/")
            PageRef(n - 1, full ?: n.toString(), th?.let { Thumb(it) })
        }

        info.add(0, "Length" to "$count pages")
        val cover = panel.selectFirst("img")?.let { it.attr("data-src").ifEmpty { it.attr("src") } }.orEmpty()
        val gallery = g.copy(
            title = title,
            thumb = g.thumb.ifEmpty { absolute(cover) },
            category = tags.firstOrNull { it.ns == "parody" }?.name ?: g.category,
            language = tags.firstOrNull { it.ns == "language" }?.name ?: g.language,
            pages = count,
            posted = posted,
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            tags = tags,
            pageCount = count,
            chunkSize = count.coerceAtLeast(1),
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        if (attempt == 0 && page.ref.startsWith("http")) return page.ref
        val n = page.ref.toIntOrNull() ?: (page.index + 1)
        if (attempt == 0) synchronized(pictures) { pictures["${g.id}#$n"] }?.let { return it }

        val html = Net.get("$base/${g.id}/read/$n")
        val doc = Jsoup.parse(html, base)
        val img = doc.selectFirst("div.reader img") ?: throw SourceException("Could not find the picture on page $n.")
        val url = absolute(img.attr("data-src").ifEmpty { img.attr("src") })
        if (url.isEmpty()) throw SourceException("Could not find the picture on page $n.")

        // The reader page preloads the following pictures (then the previous one); keep the following ones.
        val total = if (g.pages > 0) g.pages else doc.select("a[href*=/read/]").mapNotNull {
            readHref.find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
        }.maxOrNull() ?: 0
        val ahead = urlInText.findAll(preloadBlock.find(html)?.groupValues?.get(1).orEmpty()).map { it.value }.toList()
        synchronized(pictures) {
            pictures["${g.id}#$n"] = url
            for (i in 0 until minOf(3, total - n, ahead.size)) pictures["${g.id}#${n + 1 + i}"] = ahead[i]
        }
        return url
    }

    private suspend fun loadPopularTags() {
        if (popularTagsLoaded) return
        try {
            for (page in 1..2) {
                if (page > 1) delay(400)
                val doc = Jsoup.parse(Net.get("$base/tags?sort=popular" + (if (page > 1) "&page=$page" else "")), base)
                for (a in doc.select("article.doujin-container h2.title a[href^=/tag/]")) {
                    val tagName = a.text().trim()
                    val slug = a.attr("href").trim('/').substringAfter('/')
                    if (tagName.isNotEmpty() && slug.isNotEmpty()) slugs.putIfAbsent(key("tag", tagName), slug)
                }
            }
            popularTagsLoaded = true
        } catch (_: Exception) {
            // Suggestions stay limited to the tags already seen.
        }
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = Tag.parse(text).name
        if (q.isEmpty()) return emptyList()
        loadPopularTags()
        return slugs.keys
            .map { Tag(it.substringBefore(':'), it.substringAfter(':')) }
            .filter { it.name.contains(q) }
            .sortedWith(compareBy({ !it.name.startsWith(q) }, { it.name.length }, { it.name }))
            .take(12)
    }

    override fun webUrl(g: Gallery) = "$base/${g.id}"
}
