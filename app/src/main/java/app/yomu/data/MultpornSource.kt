package app.yomu.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Multporn (a Drupal site). A gallery id is the page path, e.g. "comics/some_title", "hentai_manga/some_title" or
 * "mp123456" for user uploads. The pictures of a gallery come from the Juicebox XML feed that its page points to.
 * Tags, authors, sections and characters are taxonomy pages that differ per kind of gallery (/category/x for
 * comics, /category_hentai/x for manga and so on), so we remember the real path of every one we see.
 */
class MultpornSource : Source {
    override val id = "mp"
    override val name = "Multporn"
    private val base = "https://multporn.net"

    override val sorts = listOf(
        SortOption("new", "Newest"),
        SortOption("updated", "Recently updated"),
        SortOption("views", "Most viewed"),
        SortOption("today", "Popular today", usesQuery = false),
        SortOption("bookmarks", "Most bookmarked", usesQuery = false),
    )
    override val supportsExclude = false

    /** One kind of gallery, with its number in the three different filter forms of the site. */
    private class Kind(val name: String, val newType: String, val bestType: String, val searchType: String, val prefix: String)

    private val kinds = listOf(
        Kind("Comics", "1", "1", "2", "comics/"),
        Kind("Hentai manga", "3", "3", "9", "hentai_manga/"),
        Kind("User uploads", "2", "2", "14", "mp"),
        Kind("Cartoon pictures", "4", "4", "12", "pictures/"),
        Kind("Hentai pictures", "6", "6", "12", "hentai/"),
        Kind("Artist albums", "12", "13", "1", "authors/"),
    )
    override val categories = kinds.map { it.name }

    private val languageIds = linkedMapOf("english" to "1", "german" to "2", "russian" to "3", "chinese" to "4", "spanish" to "5")
    override val languages = languageIds.keys.toList()

    private val userUpload = Regex("mp\\d+")

    /** First path segments of things that are not picture galleries. */
    private val notGalleries = setOf(
        "video", "videos", "hentai_video", "hentai_videos", "games", "game", "flash", "forum", "user", "users",
        "node", "search", "comment", "new", "best", "random",
    )

    /** Where each kind of term may live, tried in this order when we have not seen the term yet. */
    private val vocabularies = mapOf(
        "tag" to listOf("category", "category_hentai"),
        "artist" to listOf("authors_comics", "authors_hentai_comics", "authors_albums", "user_content/artists"),
        "parody" to listOf("comics", "manga", "pictures"),
        "character" to listOf("characters", "characters_hentai"),
        "language" to listOf("user_content/languages"),
    )

    /** "ns:name" (lowercase) to the taxonomy paths seen for it. */
    private val known = ConcurrentHashMap<String, MutableSet<String>>()
    private val indexLock = Mutex()
    @Volatile private var indexNext: String? = "/category_comic"

    private fun remember(ns: String, name: String, path: String?) {
        val n = name.trim().lowercase()
        if (n.isEmpty() || path.isNullOrEmpty()) return
        known.getOrPut("$ns:$n") { Collections.synchronizedSet(LinkedHashSet<String>()) }.add(path)
    }

    // ---- listing ----

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val sort = spec.sort.ifEmpty { "new" }
        val selected = spec.categories?.let { names -> kinds.filter { it.name in names } }.orEmpty()
        val single = selected.singleOrNull()
        val fixed = sort == "today" || sort == "bookmarks"
        val words = (listOf(spec.text.trim()) + spec.include.map { it.name.trim() }).filter { it.isNotEmpty() }.joinToString(" ")
        // Tag and section pages hold one kind of gallery each; only the mixed lists need the kind filter.
        val termBrowse = spec.parent.isNotEmpty() || (!fixed && spec.text.isBlank() && spec.include.isNotEmpty())

        var doc = when {
            cursor != null -> fetch(absolute(cursor))
            spec.parent.isNotEmpty() -> fetch(termUrl(spec.parent, sort))
            fixed -> fetch(bestUrl(sort, single))
            spec.text.isNotBlank() -> fetch(searchUrl(words, single))
            spec.include.isNotEmpty() -> {
                val tag = spec.include.first()
                firstWithItems(termPaths(tag, selected).map { termUrl(it, sort) })
                    // Not a tag page we can find: fall back to a plain search for the words.
                    ?: fetch(searchUrl(words, single))
            }
            sort == "views" -> fetch(bestUrl(sort, single))
            else -> fetch(newUrl(sort, single, spec.language))
        }

        val filterKinds = !termBrowse && selected.size > 1
        fun keep(g: Gallery): Boolean = !filterKinds || (kindOf(g.id)?.let { it in selected } ?: false)

        var items = parseItems(doc).filter { keep(it) }
        var next = nextLink(doc)
        var hops = 0
        // A page can come back empty after filtering; look a little further before giving up.
        while (items.isEmpty() && next != null && hops < 2) {
            delay(300)
            doc = fetch(absolute(next))
            items = parseItems(doc).filter { keep(it) }
            next = nextLink(doc)
            hops++
        }
        return ListPage(items, if (items.isEmpty()) null else next)
    }

    private suspend fun fetch(url: String): Document = Jsoup.parse(Net.get(url), base)

    private fun nextLink(doc: Document): String? =
        doc.selectFirst("li.pager-next a[href]")?.attr("href")?.takeIf { it.isNotBlank() }

    /** The first of [urls] that exists and lists galleries, or null. */
    private suspend fun firstWithItems(urls: List<String>): Document? {
        for ((i, u) in urls.withIndex()) {
            if (i > 0) delay(300)
            val html = try {
                Net.get(u)
            } catch (e: SourceException) {
                if (e.message?.contains("404") == true) continue else throw e
            }
            val doc = Jsoup.parse(html, base)
            if (parseItems(doc).isNotEmpty()) return doc
        }
        return null
    }

    private fun newUrl(sort: String, kind: Kind?, language: String): String =
        "$base/new".toHttpUrl().newBuilder()
            .addQueryParameter("type", kind?.newType ?: "All")
            .addQueryParameter("language", languageIds[language.lowercase()] ?: "All")
            .addQueryParameter("sort_by", if (sort == "updated") "changed" else "created")
            .addQueryParameter("sort_order", "DESC")
            .build().toString()

    private fun bestUrl(sort: String, kind: Kind?): String =
        "$base/best".toHttpUrl().newBuilder()
            .addQueryParameter("type", kind?.bestType ?: "All")
            .addQueryParameter(
                "sort_by",
                when (sort) {
                    "today" -> "daycount"
                    "bookmarks" -> "count"
                    else -> "totalcount_1"
                },
            )
            .addQueryParameter("sort_order", "DESC")
            .build().toString()

    private fun searchUrl(words: String, kind: Kind?): String =
        "$base/search".toHttpUrl().newBuilder()
            .addQueryParameter("search", words)
            // 2 = galleries themselves, without the sections that contain them.
            .addQueryParameter("i_type", "2")
            .addQueryParameter("node_type", kind?.searchType ?: "All")
            .build().toString()

    /** A tag, author, section or character page. These sort by title unless told otherwise. */
    private fun termUrl(path: String, sort: String): String {
        val by = when (sort) {
            "views", "today" -> "totalcount"
            "bookmarks" -> "value"
            else -> "created"
        }
        return "$base/${path.trim('/')}?sort_by=$by&sort_order=DESC"
    }

    private fun termPaths(t: Tag, selected: List<Kind>): List<String> {
        val tagName = t.name.trim().lowercase()
        val ns = if (vocabularies.containsKey(t.ns)) t.ns else "tag"
        val slug = tagName.replace(Regex("[^a-z0-9]+"), "_").trim('_')
        val cached = known["$ns:$tagName"]?.let { set -> synchronized(set) { set.toList() } }.orEmpty()
        val guessed = if (slug.isEmpty()) emptyList() else vocabularies.getValue(ns).map { "$it/$slug" }
        val preferHentai = selected.isNotEmpty() && selected.all { it.name.startsWith("Hentai") }
        return (cached + guessed).distinct().sortedBy { it.contains("hentai") != preferHentai }
    }

    /** The "next page" link of a listing, turned back into a full URL on this site. */
    private fun absolute(link: String): String {
        val full = when {
            link.startsWith("$base/") -> link
            link.startsWith("/") && !link.startsWith("//") -> base + link
            else -> throw SourceException("Could not load the next page.")
        }
        return full.toHttpUrlOrNull()?.toString() ?: throw SourceException("Could not load the next page.")
    }

    /** Site path of a link ("comics/some_title"), or null when it leaves the site. */
    private fun pathOf(href: String): String? {
        val h = href.trim()
        val local = when {
            h.startsWith("$base/") -> h.removePrefix(base)
            h.startsWith("/") && !h.startsWith("//") -> h
            else -> return null
        }
        return local.substringBefore('#').substringBefore('?').trim('/').takeIf { it.isNotEmpty() }
    }

    private fun kindOf(path: String): Kind? =
        kinds.firstOrNull { k -> if (k.prefix == "mp") userUpload.matches(path) else path.startsWith(k.prefix) }

    private fun clean(url: String): String {
        val u = url.trim()
        val full = when {
            u.startsWith("https://") -> u
            u.startsWith("http://") -> "https://" + u.removePrefix("http://")
            u.startsWith("//") -> "https:$u"
            u.startsWith("/") -> base + u
            else -> return ""
        }
        return full.toHttpUrlOrNull()?.toString() ?: ""
    }

    private fun imageOf(row: Element): String {
        for (img in row.select("a[href] img")) {
            val src = clean(img.attr("data-src").ifEmpty { img.attr("src") })
            if (src.isNotEmpty()) return src
        }
        return ""
    }

    /** Galleries of the main list of a page (not of the "random" side blocks). */
    private fun parseItems(doc: Document): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (field in doc.select(".view-display-id-page .views-field-title, .view-display-id-page .views-field-item-label")) {
            val a = field.selectFirst("a[href]") ?: continue
            val path = pathOf(a.attr("href")) ?: continue
            if (path.substringBefore('/') in notGalleries) continue
            val row = field.parent() ?: continue
            val tags = ArrayList<Tag>()
            for (t in row.select("[class*=category] a[href]")) {
                val tagName = t.text().trim().lowercase()
                val tagPath = pathOf(t.attr("href")) ?: continue
                if (tagName.isEmpty() || !tagPath.startsWith("category")) continue
                tags += Tag("tag", tagName)
                remember("tag", tagName, tagPath)
            }
            out.putIfAbsent(
                path,
                Gallery(
                    sourceId = id,
                    id = path,
                    title = a.text().trim(),
                    thumb = imageOf(row),
                    category = kindOf(path)?.name.orEmpty(),
                    rating = row.selectFirst(".average-rating span")?.text()?.trim()?.toFloatOrNull() ?: -1f,
                    tags = tags.distinct(),
                ),
            )
        }
        return out.values.toList()
    }

    // ---- one gallery ----

    private val configPattern = Regex("\"configUrl\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")

    /** Address of the Juicebox XML feed named in a gallery page, or null when the page has no gallery. */
    private fun configUrl(html: String): String? {
        val raw = configPattern.find(html)?.groupValues?.get(1) ?: return null
        // The address sits in a JSON string ("\/juicebox\/xml\/..."), so let the JSON parser undo the escapes.
        var decoded = try {
            JSONObject("{\"u\":\"$raw\"}").optString("u")
        } catch (_: Exception) {
            ""
        }
        if (decoded.isEmpty()) decoded = raw.replace("\\/", "/").replace("\\u0026", "&")
        return clean(decoded).takeIf { it.isNotEmpty() }
    }

    private fun namespaceOf(field: Element): String {
        val cls = field.classNames().firstOrNull { it.startsWith("field-name-") }.orEmpty()
        val label = field.selectFirst(".field-label")?.text().orEmpty().lowercase()
        return when {
            "language" in cls || "language" in label -> "language"
            "character" in cls || "character" in label -> "character"
            "category" in cls || "tag" in label -> "tag"
            "author" in cls || "artist" in cls || "author" in label || "artist" in label -> "artist"
            "group" in cls || "section" in cls || cls.endsWith("-gr") || "section" in label -> "parody"
            else -> "tag"
        }
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val html = Net.get("$base/${g.id}")
        val doc = Jsoup.parse(html, base)
        val title = doc.selectFirst("h1#page-title")?.text().orEmpty().ifEmpty { g.title }
        val config = configUrl(html)
        if (config == null) {
            // A section page: it lists galleries instead of holding pictures.
            val children = parseItems(doc)
            if (children.isEmpty()) throw SourceException("Nothing to read here: this is not a picture gallery.")
            return GalleryDetail(gallery = g.copy(title = title, thumb = g.thumb.ifEmpty { children.first().thumb }), children = children)
        }

        val tags = ArrayList<Tag>()
        for (field in doc.select("div.field")) {
            // Taxonomy fields are the ones with a direct list of links.
            if (field.children().none { it.tagName() == "ul" && it.hasClass("links") }) continue
            val ns = namespaceOf(field)
            for (a in field.select("ul.links a[href]")) {
                val tagName = a.text().trim().lowercase()
                if (tagName.isEmpty()) continue
                tags += Tag(ns, tagName)
                remember(ns, tagName, pathOf(a.attr("href")))
            }
        }

        val xml = Jsoup.parse(Net.get(config), base, Parser.xmlParser())
        val pages = ArrayList<PageRef>()
        for (image in xml.select("image")) {
            fun at(key: String) = clean(image.attributes().getIgnoreCase(key))
            // Original file first, then the large and medium renditions as fallbacks.
            val files = listOf(at("linkURL"), at("largeImageURL"), at("imageURL")).filter { it.isNotEmpty() }.distinct()
            if (files.isEmpty()) continue
            val th = at("thumbURL").ifEmpty { at("smallImageURL") }
            pages += PageRef(pages.size, files.joinToString("|"), if (th.isEmpty()) null else Thumb(th))
        }
        if (pages.isEmpty()) throw SourceException("No pages found for this gallery.")

        val rating = doc.selectFirst(".average-rating span")?.text()?.trim()?.toFloatOrNull() ?: -1f
        val votes = doc.selectFirst(".total-votes span")?.text()?.trim().orEmpty()
        val info = ArrayList<Pair<String, String>>()
        info += "Pages" to pages.size.toString()
        kindOf(g.id)?.let { info += "Kind" to it.name }
        for ((ns, label) in listOf("artist" to "Author", "parody" to "Section", "character" to "Characters", "language" to "Language")) {
            val names = tags.filter { it.ns == ns }.map { it.name }.distinct()
            if (names.isNotEmpty()) info += label to names.joinToString(", ")
        }
        if (rating >= 0f) info += "Rating" to (if (votes.isEmpty()) "$rating / 5" else "$rating / 5 ($votes votes)")

        val gallery = g.copy(
            title = title,
            thumb = g.thumb.ifEmpty { pages.first().thumb?.url.orEmpty() },
            category = kindOf(g.id)?.name.orEmpty().ifEmpty { g.category },
            language = tags.firstOrNull { it.ns == "language" }?.name.orEmpty().ifEmpty { g.language },
            pages = pages.size,
            rating = rating,
            tags = tags.distinct(),
        )
        return GalleryDetail(
            gallery = gallery,
            tags = tags.distinct(),
            pageCount = pages.size,
            chunkSize = pages.size,
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        val files = page.ref.split('|').filter { it.isNotEmpty() }
        if (files.isEmpty()) throw SourceException("This page has no picture.")
        return files[Math.floorMod(attempt, files.size)]
    }

    // ---- tags ----

    /** Reads the site's list of comic tags once (a few short pages). Keeps what it has if it is interrupted. */
    private suspend fun loadTagIndex() = indexLock.withLock {
        var loaded = 0
        while (loaded < 10) {
            val link = indexNext ?: break
            if (loaded > 0) delay(250)
            val doc = fetch(absolute(link))
            for (a in doc.select(".view-content a[href^=/category/]")) remember("tag", a.text(), pathOf(a.attr("href")))
            indexNext = nextLink(doc)
            loaded++
        }
        if (loaded >= 10) indexNext = null
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        if (indexNext != null) {
            try {
                loadTagIndex()
            } catch (_: SourceException) {
                // Offer what we already know.
            }
        }
        return known.keys.map { Tag(it.substringBefore(':'), it.substringAfter(':')) }
            .filter { it.name.contains(q) }
            .sortedWith(compareBy<Tag>({ !it.name.startsWith(q) }, { it.ns != "tag" }, { it.name }))
            .take(12)
    }

    override fun webUrl(g: Gallery) = "$base/${g.id}"
}
