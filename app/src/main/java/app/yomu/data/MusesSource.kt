package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * 8muses organises comics as albums inside albums (publisher > series > issue), with the pictures at the bottom.
 * A gallery id here is the album path after /porn/album/.
 */
class MusesSource : Source {
    override val id = "8m"
    override val name = "8muses"
    private val base = "https://comics.8muses.com"

    override val sorts = listOf(
        SortOption("like", "Most liked"),
        SortOption("date", "Newest"),
        SortOption("az", "A to Z"),
        SortOption("top", "Top albums", usesQuery = false),
    )
    override val supportsExclude = false
    override val coverRatio = 1.15f

    @Volatile private var siteTags: List<Tag> = emptyList()

    private fun slug(t: Tag) = t.name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val sort = spec.sort.ifEmpty { "like" }
        if (sort == "top" && spec.parent.isEmpty()) {
            return ListPage(parseAlbums(Jsoup.parse(Net.get("$base/porn/top"), base)), null)
        }
        val sortParam = if (sort == "top") "like" else sort
        val words = (listOf(spec.text.trim()) + (if (spec.text.isBlank()) emptyList() else spec.include.map { it.name }))
            .filter { it.isNotEmpty() }.joinToString(" ")
        val url = when {
            spec.parent.isNotEmpty() -> pathUrl("/porn/album/${spec.parent}", page, sortParam)
            words.isNotEmpty() -> "$base/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", words)
                .addQueryParameter("sort", sortParam)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
            spec.include.isNotEmpty() -> pathUrl("/porn/tag/${slug(spec.include.first())}", page, sortParam)
            else -> pathUrl("/porn", page, sortParam)
        }
        val doc = Jsoup.parse(Net.get(url), base)
        rememberTags(doc)
        val items = parseAlbums(doc)
        return ListPage(items, if (items.isNotEmpty() && hasPage(doc, page + 1)) (page + 1).toString() else null)
    }

    private fun pathUrl(path: String, page: Int, sort: String): String =
        base + path + (if (page > 1) "/$page" else "") + "?sort=$sort"

    private fun hasPage(doc: Document, wanted: Int): Boolean =
        doc.select("span.page a[href]").any { a ->
            val href = a.attr("href")
            val n = Regex("[?&]page=(\\d+)").find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("/(\\d+)(?:\\?.*)?$").find(href)?.groupValues?.get(1)?.toIntOrNull()
            n != null && n >= wanted
        }

    private fun parseAlbums(doc: Document): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (a in doc.select("a.c-tile[href^=/porn/album/]")) {
            val path = a.attr("href").removePrefix("/porn/album/").substringBefore('?').trim('/')
            if (path.isEmpty()) continue
            val img = a.selectFirst("img")
            val src = img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() }
            val segments = path.split('/')
            out.putIfAbsent(
                path,
                Gallery(
                    sourceId = id,
                    id = path,
                    title = a.selectFirst(".title-text")?.text().orEmpty().ifEmpty { a.attr("title") }.ifEmpty { segments.last().replace('-', ' ') },
                    thumb = absolute(src),
                    // Shows whose album this is, e.g. the artist or studio it belongs to.
                    category = AlbumPath.artistName(path),
                ),
            )
        }
        return out.values.toList()
    }

    private fun absolute(src: String) = when {
        src.isEmpty() -> ""
        src.startsWith("http") -> src
        src.startsWith("//") -> "https:$src"
        else -> base + src
    }

    private fun rememberTags(doc: Document) {
        if (siteTags.isNotEmpty()) return
        val tags = doc.select("a[href^=/porn/tag/]").map {
            Tag("", it.attr("href").removePrefix("/porn/tag/").substringBefore('?').replace('-', ' '))
        }.distinct()
        if (tags.isNotEmpty()) siteTags = tags
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/porn/album/${g.id}"), base)
        rememberTags(doc)
        val pictures = ArrayList<PageRef>()
        for (a in doc.select("a.c-tile[href^=/porn/picture/]")) {
            val img = a.selectFirst("img") ?: continue
            val th = absolute(img.attr("data-src").ifEmpty { img.attr("src") })
            if (!th.contains("/image/th/")) continue
            val w = img.attr("width").toIntOrNull() ?: 0
            val h = img.attr("height").toIntOrNull() ?: 0
            pictures += PageRef(pictures.size, th.replace("/image/th/", "/image/fl/"), Thumb(th, w = w, h = h))
        }
        val children = parseAlbums(doc)
        // The albums above this one, top first, as (path, name).
        val crumbs = doc.select(".top-menu-breadcrumb li a[href^=/porn/album/]").map {
            it.attr("href").removePrefix("/porn/album/").substringBefore('?').trim('/') to it.text().trim()
        }.filter { it.first.isNotEmpty() }
        val info = ArrayList<Pair<String, String>>()
        if (pictures.isNotEmpty()) info += "Length" to "${pictures.size} pages"
        val gallery = g.copy(
            title = doc.selectFirst("h1.page-title")?.text().orEmpty()
                .ifEmpty { crumbs.lastOrNull { it.first == g.id }?.second.orEmpty() }
                .ifEmpty { g.title }
                .ifEmpty { AlbumPath.pretty(g.id.substringAfterLast('/')) },
            thumb = g.thumb.ifEmpty { pictures.firstOrNull()?.thumb?.url ?: children.firstOrNull()?.thumb.orEmpty() },
            category = if (AlbumPath.isArtist(g.id)) AlbumPath.ARTIST else g.category,
            pages = pictures.size,
        )
        return GalleryDetail(
            gallery = gallery,
            pageCount = pictures.size,
            chunkSize = pictures.size.coerceAtLeast(1),
            firstPages = pictures,
            info = info,
            children = children,
            links = AlbumPath.links(id, g.id, crumbs),
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String =
        // /fl/ is the full size, /fm/ a medium copy used as a fallback.
        if (attempt % 2 == 0) page.ref else page.ref.replace("/image/fl/", "/image/fm/")

    override suspend fun suggest(text: String): List<Tag> {
        if (siteTags.isEmpty()) {
            try {
                rememberTags(Jsoup.parse(Net.get("$base/porn"), base))
            } catch (_: Exception) {
            }
        }
        val q = text.trim().lowercase()
        return siteTags.filter { it.name.contains(q) }.take(12)
    }

    override fun webUrl(g: Gallery) = "$base/porn/album/${g.id}"
}
