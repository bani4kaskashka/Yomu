package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * hentaipaw.com: server-rendered pages. A gallery id is the number in /articles/<id>.
 * Tag listings are addressed by a numeric id (/tags/149), so tag ids are remembered from the pages
 * that show them; a tag whose id is not known yet falls back to a title search.
 */
class HentaiPawSource : Source {
    override val id = "hp"
    override val name = "HentaiPaw"
    private val base = "https://hentaipaw.com"

    override val sorts = listOf(
        SortOption("new", "Newest"),
        SortOption("popular", "Popular"),
        SortOption("daily", "Top: today", usesQuery = false),
        SortOption("weekly", "Top: this week", usesQuery = false),
        SortOption("monthly", "Top: this month", usesQuery = false),
    )
    override val supportsExclude = false
    override val coverRatio = 0.67f

    private val rankSorts = setOf("daily", "weekly", "monthly")

    /** Listing path segment for each tag namespace. */
    private val sections = mapOf(
        "tag" to "tags",
        "parody" to "parodies",
        "character" to "characters",
        "artist" to "artists",
        "group" to "groups",
    )
    private val namespaces = sections.entries.associate { it.value to it.key }

    /** "ns:name" to the numeric id the site uses in its listing URLs. */
    private val tagIds = ConcurrentHashMap<String, String>()
    @Volatile private var popularTagsLoaded = false

    private val articleHref = Regex("^/articles/(\\d+)/?$")
    private val sectionHref = Regex("^/(tags|parodies|characters|artists|groups|languages|categories)/(\\d+)/?$")
    private val pageParam = Regex("[?&]page=(\\d+)")
    private val slidesBlock = Regex("slides\\\\?\":\\s*\\[(.*?)]")
    private val pageThumb = Regex("/thumbnails/\\d+\\.[A-Za-z0-9]+")
    private val urlInText = Regex("https?://[^\"\\\\\\s]+")

    private val flags = mapOf("us" to "english", "gb" to "english", "jp" to "japanese", "cn" to "chinese", "es" to "spanish", "kr" to "korean")
    private val languageNames = mapOf("日本語" to "japanese", "中文" to "chinese", "한국어" to "korean", "español" to "spanish")

    private fun key(ns: String, name: String) = "$ns:${name.trim().lowercase()}"

    private fun nsOf(t: Tag) = if (t.ns in sections) t.ns else "tag"

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val sort = spec.sort.ifEmpty { "new" }
        val text = spec.text.trim()
        val tag = spec.include.firstOrNull()
        val home = sort !in rankSorts && text.isEmpty() && tag == null && sort != "popular"
        val url = when {
            sort in rankSorts -> "$base/articles/rank?t=$sort&page=$page"
            text.isNotEmpty() -> searchUrl(text, page)
            tag != null -> {
                val known = tagId(tag)
                if (known == null) searchUrl(tag.name, page)
                else "$base/${sections.getValue(nsOf(tag))}/$known?" + (if (sort == "popular") "type=popular&" else "") + "page=$page"
            }
            sort == "popular" -> "$base/articles/rank?t=all_time&page=$page"
            else -> "$base/?page=$page"
        }
        val doc = Jsoup.parse(Net.get(url), base)
        var items = emptyList<Gallery>()
        if (home) {
            // The first page also carries a "popular" block above the newest list; the newest list follows the last heading.
            val headings = doc.select("h1")
            val grid = if (headings.size > 1) headings.last()?.nextElementSibling() else null
            if (grid != null) items = parseCards(grid)
        }
        if (items.isEmpty()) items = parseCards(doc)
        return ListPage(items, if (items.isNotEmpty() && hasPage(doc, page + 1)) (page + 1).toString() else null)
    }

    private fun searchUrl(words: String, page: Int): String =
        "$base/articles/search".toHttpUrl().newBuilder()
            .addQueryParameter("keyword", words)
            .addQueryParameter("page", page.toString())
            .build().toString()

    private fun hasPage(doc: Document, wanted: Int): Boolean =
        doc.select("nav[aria-label=pagination] a[href]").any { a ->
            val n = pageParam.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
            n != null && n >= wanted
        }

    private fun parseCards(scope: Element): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (a in scope.select("a[href^=/articles/]")) {
            val gid = articleHref.find(a.attr("href"))?.groupValues?.get(1) ?: continue
            val img = a.selectFirst("img") ?: continue
            val src = img.attr("data-src").ifEmpty { img.attr("src") }
            val flag = a.selectFirst("span.fi")?.classNames()?.firstOrNull { it.startsWith("fi-") }?.removePrefix("fi-").orEmpty()
            out.putIfAbsent(
                gid,
                Gallery(
                    sourceId = id,
                    id = gid,
                    title = a.selectFirst("div[title]")?.attr("title").orEmpty().ifEmpty { img.attr("alt") },
                    thumb = absolute(src),
                    language = flags[flag].orEmpty(),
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

    private suspend fun tagId(t: Tag): String? {
        val ns = nsOf(t)
        tagIds[key(ns, t.name)]?.let { return it }
        if (ns == "tag") {
            loadPopularTags()
            tagIds[key(ns, t.name)]?.let { return it }
        }
        return null
    }

    private suspend fun loadPopularTags() {
        if (popularTagsLoaded) return
        try {
            val doc = Jsoup.parse(Net.get("$base/tags/popular"), base)
            for (a in doc.select("a[href^=/tags/]")) {
                val m = sectionHref.find(a.attr("href")) ?: continue
                val tagName = a.attr("title").ifEmpty { a.text() }.trim()
                if (tagName.isNotEmpty()) tagIds.putIfAbsent(key("tag", tagName), m.groupValues[2])
            }
            popularTagsLoaded = true
        } catch (_: Exception) {
            // Suggestions and tag lookups simply stay limited to what was already seen.
        }
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/articles/${g.id}"), base)
        val box = doc.selectFirst("#article-tag-information")
        val title = (box?.parent()?.selectFirst("h1") ?: doc.selectFirst("h1"))?.text().orEmpty().ifEmpty { g.title }

        val tags = ArrayList<Tag>()
        val info = ArrayList<Pair<String, String>>()
        var language = g.language
        var category = g.category
        if (box != null) {
            for (h in box.select("h3")) {
                val row = h.parent() ?: continue
                for (a in row.select("a[href]")) {
                    val m = sectionHref.find(a.attr("href")) ?: continue
                    val value = a.text().trim()
                    if (value.isEmpty()) continue
                    when (val section = m.groupValues[1]) {
                        "languages" -> {
                            language = languageNames[value.lowercase()] ?: value.lowercase()
                            info += "Language" to value
                        }
                        "categories" -> {
                            category = value
                            info += "Category" to value
                        }
                        else -> {
                            val ns = namespaces[section] ?: "tag"
                            val tag = Tag(ns, value.lowercase())
                            tagIds[key(ns, tag.name)] = m.groupValues[2]
                            if (tag !in tags) tags += tag
                        }
                    }
                }
            }
        }

        // Page thumbnails, keyed by page number.
        val thumbs = HashMap<Int, String>()
        for (a in doc.select("a[href^=/viewer]")) {
            val n = pageParam.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val img = a.selectFirst("img") ?: continue
            val src = absolute(img.attr("data-src").ifEmpty { img.attr("src") })
            if (pageThumb.containsMatchIn(src)) thumbs.putIfAbsent(n, src)
        }

        // The viewer page lists every full-size picture.
        val full = try {
            slides(g.id)
        } catch (e: SourceException) {
            if (thumbs.isEmpty()) throw e
            emptyList<String>()
        }
        val count = maxOf(full.size, thumbs.keys.maxOrNull() ?: 0)
        val thumbDir = thumbs.values.firstOrNull()?.substringBeforeLast('/')
            ?: full.firstOrNull()?.substringBeforeLast('/')?.substringBeforeLast('/')?.let { "$it/thumbnails" }
        val thumbExt = thumbs.values.firstOrNull()?.substringAfterLast('.', "webp") ?: "webp"
        val pages = (1..count).map { n ->
            val th = thumbs[n] ?: thumbDir?.let { "$it/$n.$thumbExt" }
            PageRef(n - 1, full.getOrNull(n - 1) ?: "p:$n", th?.let { Thumb(it) })
        }

        info += "Length" to "$count pages"
        val cover = doc.select("img[src*=/${g.id}/thumbnails/cover]").firstOrNull()?.attr("src").orEmpty()
        val gallery = g.copy(
            title = title,
            thumb = g.thumb.ifEmpty { absolute(cover) },
            category = category,
            language = language,
            pages = count,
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

    private val slideCache = object : LinkedHashMap<String, List<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean = size > 20
    }

    /** Full-size picture URLs of a gallery, in page order, read from the data embedded in its viewer page. */
    private suspend fun slides(gid: String): List<String> {
        synchronized(slideCache) { slideCache[gid] }?.let { return it }
        val html = Net.get("$base/viewer?articleId=$gid&page=1")
        val block = slidesBlock.find(html)?.groupValues?.get(1).orEmpty()
        val urls = urlInText.findAll(block).map { it.value }.toList()
        if (urls.isNotEmpty()) synchronized(slideCache) { slideCache[gid] = urls }
        return urls
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        if (page.ref.startsWith("http")) return page.ref
        val n = page.ref.removePrefix("p:").toIntOrNull() ?: (page.index + 1)
        return slides(g.id).getOrNull(n - 1) ?: throw SourceException("Could not find the picture for page $n.")
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = Tag.parse(text).name
        if (q.isEmpty()) return emptyList()
        loadPopularTags()
        return tagIds.keys
            .map { Tag(it.substringBefore(':'), it.substringAfter(':')) }
            .filter { it.name.contains(q) }
            .sortedWith(compareBy({ !it.name.startsWith(q) }, { it.name.length }, { it.name }))
            .take(12)
    }

    override fun webUrl(g: Gallery) = "$base/articles/${g.id}"
}
