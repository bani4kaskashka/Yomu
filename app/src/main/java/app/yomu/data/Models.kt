package app.yomu.data

data class Tag(val ns: String, val name: String) {
    val label: String get() = if (ns.isEmpty()) name else "$ns:$name"

    companion object {
        fun parse(s: String): Tag {
            val i = s.indexOf(':')
            return if (i > 0) Tag(s.substring(0, i).trim().lowercase(), s.substring(i + 1).trim().lowercase())
            else Tag("", s.trim().lowercase())
        }
    }
}

data class Gallery(
    val sourceId: String,
    val id: String,
    val token: String = "",
    val title: String = "",
    val thumb: String = "",
    val category: String = "",
    val language: String = "",
    val pages: Int = 0,
    val rating: Float = -1f,
    val favorites: Int = -1,
    val posted: String = "",
    val uploader: String = "",
    val tags: List<Tag> = emptyList(),
) {
    val key: String get() = "$sourceId:$id"
}

/** A page thumbnail. When [sheetW] > 0 the image at [url] is a sprite sheet and this thumb is the slice at [x]. */
data class Thumb(
    val url: String,
    val x: Int = 0,
    val w: Int = 0,
    val h: Int = 0,
    val sheetW: Int = 0,
    val sheetH: Int = 0,
) {
    val isSprite: Boolean get() = sheetW > 0 && w > 0 && h > 0
    val ratio: Float get() = if (w > 0 && h > 0) w.toFloat() / h else 0f
}

/** One page of a gallery. [ref] is whatever the source needs to resolve the full image later. */
data class PageRef(val index: Int, val ref: String, val thumb: Thumb? = null, val ratio: Float = 0f)

data class GalleryDetail(
    val gallery: Gallery,
    val altTitle: String = "",
    val tags: List<Tag> = emptyList(),
    val pageCount: Int = 0,
    val chunkSize: Int = 1,
    val firstPages: List<PageRef> = emptyList(),
    val info: List<Pair<String, String>> = emptyList(),
    /** Sub-albums, for sites that nest albums inside albums. */
    val children: List<Gallery> = emptyList(),
    /** Albums this one sits in, such as its artist's album with everything else they made. */
    val links: List<AlbumLink> = emptyList(),
) {
    /** True when this is only a container of other albums and has nothing to read itself. */
    val isFolder: Boolean get() = pageCount == 0 && children.isNotEmpty()
}

/** A way from a comic to an album it belongs to. [role] is the label shown next to it, such as "Artist". */
data class AlbumLink(val role: String, val album: Gallery)

/**
 * Sites like 8muses and Erofus have no artist pages as such: the artist (or studio) is the album at the top
 * of the path, with everything they made inside it. This turns the albums above a comic into links.
 */
object AlbumPath {
    const val ARTIST = "Artist"
    const val SERIES = "Part of"

    /** Catch-all shelves such as "Various Authors" hold one artist per sub-album, so the artist is one step down. */
    private fun isShelf(segment: String) = segment.lowercase().filter { it.isLetter() }.startsWith("various")

    /** How many leading parts of an album path name the artist. */
    fun artistDepth(segments: List<String>): Int = if (segments.size > 1 && isShelf(segments[0])) 2 else 1

    /** True when the album at [path] is an artist's own album. */
    fun isArtist(path: String): Boolean {
        val segments = path.split('/')
        return segments.size == artistDepth(segments) && !isShelf(segments.last())
    }

    /** Readable name for a path part when the site gives none. */
    fun pretty(segment: String): String =
        runCatching { java.net.URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment).replace('-', ' ').replace('_', ' ').trim()

    /**
     * Links for the album at [path]. [ancestors] are the albums above it, top first, as (path, title) pairs.
     * The album itself gets no link, so an artist's own album has none.
     */
    fun links(sourceId: String, path: String, ancestors: List<Pair<String, String>>): List<AlbumLink> {
        val depth = artistDepth(path.split('/'))
        return ancestors.filter { it.first.isNotEmpty() && it.first != path }.mapNotNull { (p, title) ->
            val n = p.split('/').size
            val album = Gallery(sourceId = sourceId, id = p, title = title.ifBlank { pretty(p.substringAfterLast('/')) })
            when {
                n < depth -> null
                n == depth -> AlbumLink(ARTIST, album.copy(category = ARTIST))
                else -> AlbumLink(SERIES, album)
            }
        }
    }

    /** Name of the artist album a path sits in, for showing under a title in listings. */
    fun artistName(path: String): String {
        val segments = path.split('/')
        val depth = artistDepth(segments)
        return if (segments.size > depth) pretty(segments[depth - 1]) else ""
    }
}

data class SearchSpec(
    val text: String = "",
    val include: List<Tag> = emptyList(),
    val exclude: List<Tag> = emptyList(),
    val sort: String = "",
    /** null means every category. */
    val categories: Set<String>? = null,
    val language: String = "",
    val minRating: Int = 0,
    val minPages: Int = 0,
    val maxPages: Int = 0,
    /** Browse inside this album (sites with nested albums). */
    val parent: String = "",
    val parentTitle: String = "",
) {
    val filterCount: Int
        get() = include.size + exclude.size + (if (categories != null) 1 else 0) + (if (language.isNotEmpty()) 1 else 0) +
            (if (minRating > 0) 1 else 0) + (if (minPages > 0 || maxPages > 0) 1 else 0)
}

data class SortOption(val id: String, val label: String, val usesQuery: Boolean = true)

data class ListPage(val items: List<Gallery>, val next: String?)

class SourceException(message: String) : Exception(message)

interface Source {
    val id: String
    val name: String
    val sorts: List<SortOption>
    val categories: List<String> get() = emptyList()
    val languages: List<String> get() = emptyList()
    val supportsMinRating: Boolean get() = false
    val supportsPageRange: Boolean get() = false
    val supportsExclude: Boolean get() = true
    /** Width / height of cover thumbnails in listings. */
    val coverRatio: Float get() = 0.7f

    suspend fun list(spec: SearchSpec, cursor: String?): ListPage
    suspend fun detail(g: Gallery): GalleryDetail
    /** Pages of chunk [chunk] (chunk 0 is already in [GalleryDetail.firstPages]). */
    suspend fun pages(g: Gallery, chunk: Int): List<PageRef>
    /** Full image URL for a page. [attempt] > 0 asks for an alternative after a failed load. */
    suspend fun image(g: Gallery, page: PageRef, attempt: Int): String
    suspend fun suggest(text: String): List<Tag>
    fun webUrl(g: Gallery): String
}
