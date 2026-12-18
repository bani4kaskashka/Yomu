package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Erofus files comics as albums inside albums (artist or studio > series > comic), with the pictures at the bottom.
 * A gallery id here is the album path after /comics/.
 */
class ErofusSource : Source {
    override val id = "ero"
    override val name = "Erofus"
    private val base = "https://www.erofus.com"

    override val sorts = listOf(
        SortOption("recent", "Newest"),
        SortOption("liked", "Most liked"),
        SortOption("viewed", "Most viewed"),
        SortOption("az", "A to Z"),
    )
    override val supportsExclude = false
    override val coverRatio = 1.15f

    @Volatile private var siteTags: List<Tag> = emptyList()

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val sort = spec.sort.ifEmpty { sorts.first().id }
        // Tags on Erofus are plain searches, so words and tags go into the same box. More words narrow the results.
        val words = (listOf(spec.text.trim()) + spec.include.map { it.name }).filter { it.isNotEmpty() }.joinToString(" ")
        val url = (if (spec.parent.isNotEmpty()) "$base/comics/${spec.parent}" else "$base/").toHttpUrl().newBuilder()
            .apply {
                if (spec.parent.isEmpty() && words.isNotEmpty()) addQueryParameter("search", words)
                addQueryParameter("sort", sort)
                if (page > 1) addQueryParameter("page", page.toString())
            }
            .build().toString()
        val doc = Jsoup.parse(Net.get(url), base)
        rememberTags(doc)
        val items = parseAlbums(doc, spec.parent)
        return ListPage(items, if (items.isNotEmpty() && hasPage(doc, page + 1)) (page + 1).toString() else null)
    }

    private fun hasPage(doc: Document, wanted: Int): Boolean =
        doc.select("a[href*=page=]").any { a ->
            val n = Regex("[?&]page=(\\d+)").find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
            n != null && n >= wanted
        }

    private fun parseAlbums(doc: Document, inside: String): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (a in doc.select("a.a-click[href^=/comics/]")) {
            // A search with no matches shows a few "recommended" albums instead; those are not results.
            if (a.parents().any { it.className().contains("recommended") }) continue
            val path = a.attr("href").removePrefix("/comics/").substringBefore('?').trim('/')
            if (path.isEmpty() || path == inside) continue
            out.putIfAbsent(
                path,
                Gallery(
                    sourceId = id,
                    id = path,
                    title = a.selectFirst(".thumbnail-title")?.text().orEmpty().ifEmpty { AlbumPath.pretty(path.substringAfterLast('/')) },
                    thumb = absolute(a.selectFirst("img")?.attr("src").orEmpty()),
                    // Shows whose album this is when it turns up in a search.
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

    private fun tagsOn(doc: Document): List<Tag> =
        doc.select("a.album-tag").map { Tag("", it.text().trim().lowercase()) }.filter { it.name.isNotEmpty() }.distinct()

    private fun rememberTags(doc: Document) {
        val tags = tagsOn(doc)
        if (tags.isNotEmpty()) siteTags = (siteTags + tags).distinct().takeLast(400)
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/comics/${g.id}"), base)
        val tags = tagsOn(doc)
        rememberTags(doc)
        val pictures = ArrayList<PageRef>()
        for (a in doc.select("a.a-click[href^=/pic/]")) {
            val img = a.selectFirst("img") ?: continue
            val th = absolute(img.attr("src"))
            if (!th.contains("/thumb/")) continue
            val w = img.attr("width").toIntOrNull() ?: 0
            val h = img.attr("height").toIntOrNull() ?: 0
            pictures += PageRef(pictures.size, th.replace("/thumb/", "/medium/"), Thumb(th, w = w, h = h))
        }
        val children = parseAlbums(doc, g.id)
        val crumbs = doc.select(".navigation-breadcrumb a[href^=/comics/]").map {
            it.attr("href").removePrefix("/comics/").substringBefore('?').trim('/') to it.text().trim()
        }.filter { it.first.isNotEmpty() }
        val info = ArrayList<Pair<String, String>>()
        if (pictures.isNotEmpty()) info += "Length" to "${pictures.size} pages"
        val gallery = g.copy(
            title = crumbs.lastOrNull { it.first == g.id }?.second.orEmpty().ifEmpty { g.title }.ifEmpty { AlbumPath.pretty(g.id.substringAfterLast('/')) },
            thumb = g.thumb.ifEmpty { pictures.firstOrNull()?.thumb?.url ?: children.firstOrNull()?.thumb.orEmpty() },
            category = if (AlbumPath.isArtist(g.id)) AlbumPath.ARTIST else g.category,
            pages = pictures.size,
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            tags = tags,
            pageCount = pictures.size,
            chunkSize = pictures.size.coerceAtLeast(1),
            firstPages = pictures,
            info = info,
            children = children,
            links = AlbumPath.links(id, g.id, crumbs),
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    // The site has one reading size (/medium/); the small thumbnail is the only other copy.
    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String = page.ref

    override suspend fun suggest(text: String): List<Tag> {
        if (siteTags.isEmpty()) {
            try {
                rememberTags(Jsoup.parse(Net.get("$base/"), base))
            } catch (_: Exception) {
            }
        }
        val q = text.trim().lowercase()
        return siteTags.filter { it.name.contains(q) }.take(12)
    }

    override fun webUrl(g: Gallery) = "$base/comics/${g.id}"
}
