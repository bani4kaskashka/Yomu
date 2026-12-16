package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * HentaiFox, IMHentai, AsmHentai and ComicPorn all run the same gallery software, so one reader covers them.
 * They differ only in a few URL details, which are the constructor arguments.
 */
class GalleryCmsSource private constructor(
    override val id: String,
    override val name: String,
    private val base: String,
    /** Name of the search box parameter. */
    private val searchParam: String,
    private val galleryPath: String,
    private val readerPath: String,
    /** Tag pages are paged as /pag/N/ instead of ?page=N. */
    private val pathPaging: Boolean,
    /** Path of page N of the newest listing. */
    private val homePage: (Int) -> String,
    private val popularHome: Boolean,
    private val popularTags: Boolean,
    private val popularSearch: Boolean,
    /** The search form takes type and language switches. */
    private val searchFlags: Boolean,
) : Source {

    companion object {
        fun hentaiFox() = GalleryCmsSource(
            "hfx", "HentaiFox", "https://hentaifox.com", "q", "gallery", "g", pathPaging = true,
            homePage = { if (it > 1) "/page/$it/" else "/" },
            popularHome = false, popularTags = true, popularSearch = true, searchFlags = false,
        )

        fun imHentai() = GalleryCmsSource(
            "imh", "IMHentai", "https://imhentai.xxx", "key", "gallery", "view", pathPaging = false,
            homePage = { "/?page=$it" },
            popularHome = true, popularTags = true, popularSearch = true, searchFlags = true,
        )

        fun asmHentai() = GalleryCmsSource(
            "asm", "AsmHentai", "https://asmhentai.com", "q", "g", "gallery", pathPaging = false,
            homePage = { if (it > 1) "/?page=$it" else "/" },
            popularHome = false, popularTags = false, popularSearch = false, searchFlags = false,
        )

        fun comicPorn() = GalleryCmsSource(
            "cpx", "ComicPorn", "https://comicporn.xxx", "key", "gallery", "view", pathPaging = false,
            homePage = { "/?page=$it" },
            popularHome = false, popularTags = true, popularSearch = false, searchFlags = false,
        )

        private val typeFlags = linkedMapOf(
            "Manga" to "m", "Doujinshi" to "d", "Western" to "w", "Image Set" to "i", "Artist CG" to "a", "Game CG" to "g",
        )
        private val languageFlags = linkedMapOf(
            "english" to "en", "japanese" to "jp", "spanish" to "es", "french" to "fr",
            "korean" to "kr", "german" to "de", "russian" to "ru",
        )
        private val namespaces = setOf("tag", "artist", "parody", "character", "group", "language", "category")
        private val galleryHref = Regex("/(?:gallery|g)/(\\d+)/?$")
        private val tagHref = Regex("^(?:https?://[^/]+)?/(tag|artist|parody|character|group|language|category)/([^/]+)/?$")
        private val pageNumber = Regex("(?:[?&]page=|/page?/)(\\d+)")
        private val coverUrl = Regex("((?:https?:)?//[^\"'\\s)]+/)cover\\.(?:jpe?g|png|webp|gif)")
        private val thumbTable = Regex("g_th\\s*=\\s*\\$\\.parseJSON\\('(.+?)'\\)")
        private val extensions = mapOf("j" to "jpg", "p" to "png", "b" to "bmp", "g" to "gif", "w" to "webp")
    }

    override val sorts: List<SortOption> =
        if (popularHome || popularTags || popularSearch) listOf(SortOption("new", "Newest"), SortOption("popular", "Popular"))
        else listOf(SortOption("new", "Newest"))
    override val categories: List<String> = if (searchFlags) typeFlags.keys.toList() else emptyList()
    override val languages: List<String> = if (searchFlags) languageFlags.keys.toList() else emptyList()
    override val supportsExclude = false

    private val tagLists = ConcurrentHashMap<String, List<Tag>>()

    private fun slug(name: String) = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun absolute(src: String) = when {
        src.isEmpty() || src.startsWith("data:") -> ""
        src.startsWith("http") -> src.replaceFirst("http://", "https://")
        src.startsWith("//") -> "https:$src"
        else -> base + src
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val popular = spec.sort == "popular"
        val useTagsAsWords = spec.text.isNotBlank() || spec.include.size > 1
        val words = (listOf(spec.text.trim()) + (if (useTagsAsWords) spec.include.map { it.name } else emptyList()))
            .filter { it.isNotEmpty() }.joinToString(" ")
        val filtered = searchFlags && (spec.categories != null || spec.language.isNotEmpty())
        val home = words.isEmpty() && !filtered && spec.include.isEmpty()
        val url = when {
            words.isNotEmpty() || filtered -> searchUrl(words, page, popular, spec)
            spec.include.size == 1 -> tagUrl(spec.include.first(), page, popular)
            popular && popularHome -> "$base/popular/" + (if (page > 1) "?page=$page" else "")
            else -> base + homePage(page)
        }
        val doc = Jsoup.parse(Net.get(url), base)
        val items = parseList(doc, skipPopularBlocks = home && !popular)
        return ListPage(items, if (items.isNotEmpty() && hasPage(doc, page + 1)) (page + 1).toString() else null)
    }

    private fun searchUrl(words: String, page: Int, popular: Boolean, spec: SearchSpec): String {
        val b = "$base/search/".toHttpUrl().newBuilder().addQueryParameter(searchParam, words)
        if (searchFlags) {
            b.addQueryParameter("lt", if (popular) "0" else "1")
            b.addQueryParameter("pp", if (popular) "1" else "0")
            b.addQueryParameter("dl", "0")
            b.addQueryParameter("tr", "0")
            for ((label, key) in typeFlags) {
                b.addQueryParameter(key, if (spec.categories == null || label in spec.categories) "1" else "0")
            }
            for ((label, key) in languageFlags) {
                b.addQueryParameter(key, if (spec.language.isEmpty() || spec.language == label) "1" else "0")
            }
        } else if (popular && popularSearch) {
            b.addQueryParameter("sort", "popular")
        }
        if (page > 1) b.addQueryParameter("page", page.toString())
        return b.build().toString()
    }

    private fun tagUrl(t: Tag, page: Int, popular: Boolean): String {
        val ns = if (t.ns in namespaces) t.ns else "tag"
        var url = "$base/$ns/${slug(t.name)}/"
        if (popular && popularTags) url += "popular/"
        if (page > 1) url += if (pathPaging) "pag/$page/" else "?page=$page"
        return url
    }

    private fun hasPage(doc: Document, wanted: Int): Boolean =
        doc.select("a[href]").any { a ->
            val n = pageNumber.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
            n != null && n >= wanted
        }

    private fun parseList(doc: Document, skipPopularBlocks: Boolean): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (el in doc.select("div.thumb, div.preview_item")) {
            if (skipPopularBlocks && el.parents().any { it.className().contains("popular") }) continue
            val a = el.select("a[href]").firstOrNull { galleryHref.containsMatchIn(it.attr("href")) } ?: continue
            val gid = galleryHref.find(a.attr("href"))!!.groupValues[1]
            val img = el.select("a[href] img").firstOrNull { i -> i.parents().any { p -> p == a } } ?: a.selectFirst("img")
            val src = img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() }
            val title = el.selectFirst(".caption, .g_title, .gallery_title, .g_text h2")?.text().orEmpty()
                .ifEmpty { img?.attr("alt").orEmpty() }
            out.putIfAbsent(
                gid,
                Gallery(
                    sourceId = id,
                    id = gid,
                    title = title,
                    thumb = absolute(src),
                    category = el.selectFirst("a[href*=/category/]")?.let { linkName(it) }.orEmpty(),
                    language = el.selectFirst("a[href*=/language/]")?.let { linkName(it) }.orEmpty(),
                    pages = el.selectFirst(".g_pages")?.text()?.filter { it.isDigit() }?.toIntOrNull() ?: 0,
                ),
            )
        }
        return out.values.toList()
    }

    /** "/tag/big-breasts/" gives "big breasts". The link address is more dependable than the link text, which has counters in it. */
    private fun linkName(a: Element): String =
        a.attr("href").trimEnd('/').substringAfterLast('/').replace('-', ' ')

    private fun tagsIn(scope: Element): List<Tag> =
        scope.select("a[href]").mapNotNull { a ->
            if (a.parents().any { it.hasClass("thumb") || it.hasClass("preview_item") }) return@mapNotNull null
            val m = tagHref.find(a.attr("href")) ?: return@mapNotNull null
            Tag(m.groupValues[1], m.groupValues[2].replace('-', ' '))
        }.distinct()

    override suspend fun detail(g: Gallery): GalleryDetail {
        val html = Net.get("$base/$galleryPath/${g.id}/")
        val doc = Jsoup.parse(html, base)
        val h1 = doc.selectFirst("h1")
        val title = h1?.text().orEmpty().ifEmpty { g.title }
        val alt = h1?.nextElementSibling()?.takeIf { it.tagName() == "h2" }?.text().orEmpty()

        // Look for the tags next to the title first, so links from the "related" block are not picked up.
        var tags = emptyList<Tag>()
        var scope: Element? = h1?.parent()
        var hops = 0
        while (scope != null && tags.isEmpty() && hops < 3) {
            tags = tagsIn(scope)
            scope = scope.parent()
            hops++
        }

        val dir = coverUrl.find(html)?.groupValues?.get(1)?.let { absolute(it) }.orEmpty()
        val count = listOf("#load_pages", "#t_pages", "#pages").firstNotNullOfOrNull { doc.selectFirst(it)?.attr("value")?.toIntOrNull() }
            ?: doc.selectFirst("[data-total-pages]")?.attr("data-total-pages")?.toIntOrNull()
            ?: Regex("Pages:?\\s*(\\d+)").find(doc.text())?.groupValues?.get(1)?.toIntOrNull()
            ?: 0
        val table = thumbTable.find(html)?.groupValues?.get(1)?.let {
            try {
                JSONObject(it)
            } catch (_: Exception) {
                null
            }
        }
        val pages = ArrayList<PageRef>(count)
        if (dir.isNotEmpty()) {
            for (n in 1..count) {
                // An entry looks like "w,1280,1816": file type, width, height.
                val parts = table?.optString(n.toString()).orEmpty().split(',')
                val ext = extensions[parts.getOrNull(0)]
                val w = parts.getOrNull(1)?.toIntOrNull() ?: 0
                val h = parts.getOrNull(2)?.toIntOrNull() ?: 0
                pages += PageRef(
                    index = n - 1,
                    ref = if (ext != null) "$dir$n.$ext" else "",
                    thumb = Thumb("$dir${n}t.jpg", w = w, h = h),
                    ratio = if (w > 0 && h > 0) w.toFloat() / h else 0f,
                )
            }
        }
        val info = ArrayList<Pair<String, String>>()
        if (count > 0) info += "Length" to "$count pages"
        val gallery = g.copy(
            title = title,
            thumb = g.thumb.ifEmpty { if (dir.isNotEmpty()) dir + "cover.jpg" else "" },
            pages = pages.size,
            category = tags.firstOrNull { it.ns == "category" }?.name ?: g.category,
            language = tags.firstOrNull { it.ns == "language" && it.name != "translated" && it.name != "rewrite" }?.name ?: g.language,
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            altTitle = alt,
            tags = tags,
            pageCount = pages.size,
            chunkSize = pages.size.coerceAtLeast(1),
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        if (attempt == 0 && page.ref.isNotEmpty()) return page.ref
        // The reader page always names the exact file, so it is the fallback when the guess from the gallery page fails.
        val doc = Jsoup.parse(Net.get("$base/$readerPath/${g.id}/${page.index + 1}/"), base)
        val img = doc.selectFirst("#gimg, #fimg") ?: throw SourceException("Could not find the picture on the page.")
        return absolute(img.attr("data-src").ifEmpty { img.attr("src") })
            .ifEmpty { throw SourceException("Could not find the picture on the page.") }
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = slug(text)
        if (q.isEmpty()) return emptyList()
        val letter = if (q[0].isDigit()) "num" else q[0].toString()
        val pool = (tagList("popular") + tagList(letter)).distinct()
        val words = q.replace('-', ' ')
        return (pool.filter { it.name.startsWith(words) } + pool.filter { it.name.contains(words) }).distinct().take(12)
    }

    /** One page of the site's tag index; "popular" is the front page, a letter is that letter's page. */
    private suspend fun tagList(key: String): List<Tag> {
        tagLists[key]?.let { return it }
        val list = try {
            val doc = Jsoup.parse(Net.get(if (key == "popular") "$base/tags/" else "$base/tags/$key/"), base)
            doc.select("a[href]").mapNotNull { a ->
                val m = tagHref.find(a.attr("href")) ?: return@mapNotNull null
                if (m.groupValues[1] == "tag") Tag("tag", m.groupValues[2].replace('-', ' ')) else null
            }.distinct()
        } catch (_: Exception) {
            emptyList()
        }
        if (list.isNotEmpty()) tagLists[key] = list
        return list
    }

    override fun webUrl(g: Gallery) = "$base/$galleryPath/${g.id}/"
}
