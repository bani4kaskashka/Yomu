package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * MyHentaiGallery: flat galleries with numeric ids (/a/{id}). Every tag, artist, parody and group shares one
 * numeric id space, and the site search takes any number of those ids, so tag browsing goes through the search.
 */
class MyHentaiGallerySource : Source {
    override val id = "mhg"
    override val name = "MyHentaiGallery"
    private val base = "https://myhentaigallery.com"

    // Only "Newest" can be combined with a search; the others are fixed site-wide lists.
    override val sorts = listOf(
        SortOption("new", "Newest"),
        SortOption("views", "Most viewed", usesQuery = false),
        SortOption("favorites", "Most favorited", usesQuery = false),
        SortOption("comments", "Most commented", usesQuery = false),
        SortOption("amount", "Longest", usesQuery = false),
    )
    override val supportsExclude = false

    private val sortPaths = mapOf(
        "views" to "/views",
        "favorites" to "/favorites",
        "comments" to "/comments/1",
        "amount" to "/amount/1",
    )

    /** Lowercase tag name (also "ns:name") to the site's tag id. Filled from pages we have seen and from /tags. */
    private val tagIds = ConcurrentHashMap<String, Int>()

    private val galleryLink = Regex("(?:https?://[^/]+)?/a/(\\d+)/?")
    private val pageLink = Regex("(?:https?://[^/]+)?/a/\\d+/(\\d+)/?")
    private val tagLink = Regex("/a/(category|artist|parody|group)/(\\d+)")

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val sort = spec.sort.ifEmpty { "new" }
        val url = when {
            cursor != null -> absolute(cursor)
            sortPaths.containsKey(sort) -> base + sortPaths.getValue(sort)
            spec.text.isNotBlank() || spec.include.isNotEmpty() -> searchUrl(spec)
            else -> "$base/"
        }
        val doc = Jsoup.parse(Net.get(url), base)
        val items = parseList(doc)
        val next = doc.selectFirst("li.next a[href]")?.attr("href").orEmpty()
        return ListPage(items, next.takeIf { it.isNotEmpty() && items.isNotEmpty() })
    }

    private suspend fun searchUrl(spec: SearchSpec): String {
        val b = "$base/search".toHttpUrl().newBuilder().addQueryParameter("query", spec.text.trim())
        for (t in spec.include) b.addQueryParameter("tags[]", tagId(t).toString())
        return b.build().toString()
    }

    /** The "next page" link of a listing, turned back into a full URL on this site. */
    private fun absolute(cursor: String): String {
        val full = when {
            cursor.startsWith("$base/") -> cursor
            cursor.startsWith("/") && !cursor.startsWith("//") -> base + cursor
            else -> throw SourceException("Could not load the next page.")
        }
        return full.toHttpUrlOrNull()?.toString() ?: throw SourceException("Could not load the next page.")
    }

    private fun parseList(doc: Document): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (a in doc.select("ul.comics-grid li.item a[href]")) {
            val gid = galleryLink.matchEntire(a.attr("href").substringBefore('?'))?.groupValues?.get(1) ?: continue
            val img = a.selectFirst("img")
            val pages = Regex("\\d+").find(a.selectFirst(".number-of-pages")?.text().orEmpty())?.value?.toIntOrNull() ?: 0
            out.putIfAbsent(
                gid,
                Gallery(
                    sourceId = id,
                    id = gid,
                    title = a.selectFirst(".comic-name")?.text().orEmpty().ifEmpty { img?.attr("alt").orEmpty() },
                    thumb = imageUrl(img),
                    category = a.selectFirst(".tag-name")?.text().orEmpty(),
                    pages = pages,
                ),
            )
        }
        return out.values.toList()
    }

    /** Image address of an img element as a valid https URL (the site leaves spaces in its paths). */
    private fun imageUrl(img: Element?): String {
        if (img == null) return ""
        val src = img.attr("data-src").ifEmpty { img.attr("data-lazy-src") }.ifEmpty { img.attr("src") }.trim()
        val full = when {
            src.isEmpty() -> return ""
            src.startsWith("https://") -> src
            src.startsWith("http://") -> "https://" + src.removePrefix("http://")
            src.startsWith("//") -> "https:$src"
            src.startsWith("/") -> base + src
            else -> return ""
        }
        return full.toHttpUrlOrNull()?.toString() ?: full.replace(" ", "%20")
    }

    private suspend fun tagId(t: Tag): Int {
        val name = t.name.trim().lowercase()
        if (name.isEmpty()) throw SourceException("Empty tag.")
        tagIds["${t.ns}:$name"]?.let { return it }
        tagIds[name]?.let { return it }
        val found = lookup(name)
        val hit = found.firstOrNull { it.second.lowercase() == name }
            // The site joins synonyms with a bar, e.g. "a | b | c".
            ?: found.firstOrNull { f -> f.second.lowercase().split('|').any { it.trim() == name } }
            ?: found.singleOrNull()
            ?: throw SourceException("MyHentaiGallery has no tag named \"${t.name}\".")
        tagIds[name] = hit.first
        return hit.first
    }

    /** The site's own tag autocomplete: id and name of every tag, artist, parody and group containing [term]. */
    private suspend fun lookup(term: String): List<Pair<Int, String>> {
        val url = "$base/tags".toHttpUrl().newBuilder().addQueryParameter("term", term).build().toString()
        val body = Net.get(url)
        val arr = try {
            JSONArray(body)
        } catch (_: Exception) {
            return emptyList()
        }
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .map { it.optInt("id") to it.optString("text").trim() }
            .filter { it.first > 0 && it.second.isNotEmpty() }
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get("$base/a/${g.id}"), base)
        val head = doc.selectFirst(".comic-description")

        val tags = ArrayList<Tag>()
        if (head != null) for (a in head.select("a[href]")) {
            val m = tagLink.find(a.attr("href")) ?: continue
            val ns = if (m.groupValues[1] == "category") "tag" else m.groupValues[1]
            val tagName = a.text().trim().lowercase()
            val number = m.groupValues[2].toIntOrNull() ?: continue
            if (tagName.isEmpty()) continue
            tags += Tag(ns, tagName)
            tagIds["$ns:$tagName"] = number
            tagIds.putIfAbsent(tagName, number)
        }

        val pages = ArrayList<PageRef>()
        for (a in doc.select("ul.comics-grid li.item a[href]")) {
            val number = pageLink.matchEntire(a.attr("href").substringBefore('?'))?.groupValues?.get(1) ?: continue
            val th = imageUrl(a.selectFirst("img"))
            if (th.isEmpty()) continue
            // ref = reader page number + the full image, which sits next to the thumbnail on the CDN.
            pages += PageRef(pages.size, number + " " + th.replace("/thumbnail/", "/original/"), Thumb(th))
        }
        if (pages.isEmpty()) throw SourceException("No pages found for this gallery.")

        val favorites = doc.selectFirst(".js__count_favorite")?.text()?.trim()?.toIntOrNull() ?: -1
        val info = ArrayList<Pair<String, String>>()
        info += "Pages" to pages.size.toString()
        for ((ns, label) in listOf("artist" to "Artist", "parody" to "Parody", "group" to "Group")) {
            val names = tags.filter { it.ns == ns }.map { it.name }
            if (names.isNotEmpty()) info += label to names.joinToString(", ")
        }
        if (favorites >= 0) info += "Favorites" to favorites.toString()

        val gallery = g.copy(
            title = head?.selectFirst("h1")?.text().orEmpty().ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { pages.first().thumb?.url.orEmpty() },
            category = g.category.ifEmpty { tags.firstOrNull { it.ns == "group" }?.name.orEmpty() },
            pages = pages.size,
            favorites = favorites,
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

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        val number = page.ref.substringBefore(' ')
        val direct = page.ref.substringAfter(' ')
        if (attempt == 0) return direct
        // Fallback: ask the reader page which file it shows.
        val doc = Jsoup.parse(Net.get("$base/a/${g.id}/$number"), base)
        return doc.select("img[src*=/original/]").map { imageUrl(it) }.firstOrNull { it.isNotEmpty() } ?: direct
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim().lowercase()
        // The site itself only answers from three letters on.
        if (q.length < 3) return emptyList()
        val found = lookup(q)
        for (f in found) tagIds.putIfAbsent(f.second.lowercase(), f.first)
        return found.map { Tag("", it.second.lowercase()) }.distinct().sortedBy { !it.name.startsWith(q) }.take(12)
    }

    override fun webUrl(g: Gallery) = "$base/a/${g.id}"
}
