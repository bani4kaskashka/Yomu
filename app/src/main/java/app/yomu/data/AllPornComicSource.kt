package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONException
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.util.concurrent.ConcurrentHashMap

/**
 * allporncomic.com: a WordPress "Madara" site, so every comic is a series page with one or more chapters.
 *
 * Gallery ids: "series-slug" for a comic, "series-slug/chapter-slug" for one chapter of it.
 * A comic with a single chapter opens straight into its pages; one with several is a folder of chapters.
 */
class AllPornComicSource : Source {
    override val id = "apc"
    override val name = "AllPornComic"
    private val base = "https://allporncomic.com"

    override val sorts = listOf(
        SortOption("latest", "Latest"),
        SortOption("new-manga", "New"),
        SortOption("trending", "Trending"),
        SortOption("views", "Most viewed"),
        SortOption("rating", "Top rated"),
    )
    override val supportsExclude = false
    override val coverRatio = 0.73f

    /** "ns:name" to the slug of that tag's listing. Genre slugs often differ from the name, so they have to be learned. */
    private val known = ConcurrentHashMap<String, String>()
    @Volatile private var genresLoaded = false

    private val seriesLink = Regex("/porncomic/([^/?#]+)")
    private val chapterLink = Regex("/porncomic/([^/?#]+)/([^/?#]+)")

    private fun key(ns: String, name: String) = "$ns:${name.trim().lowercase()}"

    private fun abs(u: String): String {
        val s = u.trim()
        return when {
            s.isEmpty() || s.startsWith("data:") -> ""
            s.startsWith("https://") -> s
            s.startsWith("http://") -> "https://" + s.substring(7)
            s.startsWith("//") -> "https:$s"
            s.startsWith("/") -> base + s
            else -> "$base/$s"
        }
    }

    private fun imgUrl(img: Element?): String {
        if (img == null) return ""
        for (attr in listOf("data-src", "data-lazy-src", "data-original", "src")) {
            val v = abs(img.attr(attr))
            // The theme's grey placeholder is not a cover.
            if (v.isNotEmpty() && !v.endsWith("/dflazy.jpg")) return v
        }
        val set = img.attr("data-srcset").ifEmpty { img.attr("srcset") }
        return abs(set.split(',').firstOrNull().orEmpty().trim().substringBefore(' '))
    }

    private fun prefix(ns: String) = when (ns) {
        "artist" -> "/porncomicartist/"
        "character" -> "/characters/"
        "parody" -> "/series/"
        else -> "/porncomic-category/"
    }

    private fun namespace(t: Tag) = when (t.ns) {
        "artist", "character", "parody" -> t.ns
        "series" -> "parody"
        else -> "tag"
    }

    private fun slugify(name: String) = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** Reads the site's genre index once, for the real slug of each genre and for suggestions. */
    private suspend fun loadGenres() {
        if (genresLoaded) return
        val doc = Jsoup.parse(Net.get("$base/genresa/"), base)
        for (a in doc.select("li.cat-item a[href*=/porncomic-category/]")) learn(a)
        genresLoaded = true
    }

    /** Turns a tag link into a Tag and remembers its slug. */
    private fun learn(a: Element): Tag? {
        val path = abs(a.attr("href")).removePrefix(base).substringBefore('?').substringBefore('#')
        val ns = when {
            path.startsWith("/porncomic-category/") -> "tag"
            path.startsWith("/porncomicartist/") -> "artist"
            path.startsWith("/characters/") -> "character"
            path.startsWith("/series/") -> "parody"
            else -> return null
        }
        val slug = path.trim('/').substringAfter('/').trim('/')
        val label = a.text().trim().lowercase()
        if (slug.isEmpty() || slug.contains('/') || label.isEmpty()) return null
        known.putIfAbsent(key(ns, label), slug)
        return Tag(ns, label)
    }

    private suspend fun listingPath(t: Tag): String {
        val ns = namespace(t)
        var slug = known[key(ns, t.name)]
        if (slug == null && ns == "tag") {
            try {
                loadGenres()
            } catch (_: SourceException) {
                // Fall through to the guessed slug.
            }
            slug = known[key(ns, t.name)]
        }
        return prefix(ns) + (slug ?: slugify(t.name)) + "/"
    }

    private fun archiveUrl(path: String, page: Int, sort: String) =
        base + path + (if (page > 1) "page/$page/" else "") + "?m_orderby=$sort"

    private fun searchUrl(words: String, page: Int, sort: String): String =
        (base + (if (page > 1) "/page/$page/" else "/")).toHttpUrl().newBuilder()
            .addQueryParameter("s", words)
            .addQueryParameter("post_type", "wp-manga")
            .apply { if (sort.isNotEmpty() && sort != "latest") addQueryParameter("m_orderby", sort) }
            .build().toString()

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        if (spec.parent.isNotEmpty()) {
            val series = spec.parent.substringBefore('/')
            val doc = Jsoup.parse(Net.get("$base/porncomic/$series/"), base)
            return ListPage(chapters(doc, series, seriesTitle(doc).ifEmpty { spec.parentTitle }, cover(doc)), null)
        }
        // A cursor starting with "q" continues a listing that had to fall back to the text search.
        var searching = cursor?.startsWith("q") == true
        val page = cursor?.removePrefix("q")?.toIntOrNull() ?: 1
        val sort = spec.sort.ifEmpty { "latest" }
        val text = spec.text.trim()
        val single = spec.include.singleOrNull()
        val words = (listOf(text) + spec.include.map { it.name.trim() }).filter { it.isNotEmpty() }.joinToString(" ")
        if (text.isNotEmpty() || spec.include.size > 1) searching = true
        val html: String
        if (searching) {
            html = Net.get(searchUrl(words, page, spec.sort))
        } else if (single != null) {
            html = try {
                Net.get(archiveUrl(listingPath(single), page, sort))
            } catch (e: SourceException) {
                // The slug was a guess and the site has no such listing: look for the words instead.
                if (page != 1 || e.message?.contains("404") != true) throw e
                searching = true
                Net.get(searchUrl(words, page, spec.sort))
            }
        } else {
            html = Net.get(archiveUrl("/porncomic/", page, sort))
        }
        val doc = Jsoup.parse(html, base)
        val items = parseCards(doc)
        val more = doc.selectFirst("a.nextpostslink") != null
        val next = if (items.isNotEmpty() && more) (if (searching) "q" else "") + (page + 1) else null
        return ListPage(items, next)
    }

    private fun parseCards(doc: Document): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (card in doc.select("div.page-item-detail, article.mdr-sr-card")) {
            val a = card.selectFirst("a[href*=/porncomic/]") ?: continue
            val slug = seriesLink.find(a.attr("href"))?.groupValues?.get(1) ?: continue
            val title = card.selectFirst(".mdr-cg-title a, .mdr-sr-title a, .post-title a")?.text().orEmpty().trim()
                .ifEmpty { a.attr("title").trim() }
            val rating = card.selectFirst(".mdr-cg-rate, .mdr-sr-rate")?.text()?.trim()?.toFloatOrNull() ?: -1f
            out.putIfAbsent(
                slug,
                Gallery(
                    sourceId = id,
                    id = slug,
                    title = title.ifEmpty { slug.replace('-', ' ') },
                    thumb = imgUrl(card.selectFirst("img")),
                    rating = if (rating > 0f) rating else -1f,
                    posted = card.selectFirst(".post-on, .mdr-sr-age")?.text().orEmpty().trim(),
                ),
            )
        }
        return out.values.toList()
    }

    private fun seriesTitle(doc: Document): String =
        doc.selectFirst("h1.mdr-ci-title, .post-title h1")?.text().orEmpty().trim()

    private fun cover(doc: Document): String = imgUrl(doc.selectFirst(".mdr-ci-cover img, .summary_image img"))

    /** The chapters on a series page, in the site's reading order. */
    private fun chapters(doc: Document, series: String, title: String, cover: String): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (li in doc.select("li.wp-manga-chapter")) {
            val a = li.selectFirst("a[href*=/porncomic/]") ?: continue
            val m = chapterLink.find(a.attr("href")) ?: continue
            val cid = series + "/" + m.groupValues[2]
            val label = li.selectFirst(".mdr-ct-name")?.text().orEmpty().trim().ifEmpty { a.text().trim() }
            val count = Regex("(\\d+)").find(li.selectFirst(".mdr-ct-pages, .mdr-ct-pg")?.text().orEmpty())?.value?.toIntOrNull() ?: 0
            out.putIfAbsent(
                cid,
                Gallery(
                    sourceId = id,
                    id = cid,
                    title = if (title.isEmpty() || label.contains(title, ignoreCase = true)) label else "$label · $title",
                    thumb = imgUrl(li.selectFirst("img")).ifEmpty { cover },
                    pages = count,
                    posted = li.selectFirst(".chapter-release-date")?.text().orEmpty().trim(),
                ),
            )
        }
        return out.values.toList()
    }

    override suspend fun detail(g: Gallery): GalleryDetail =
        if (g.id.contains('/')) chapterDetail(g) else seriesDetail(g)

    private suspend fun seriesDetail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get(webUrl(g)), base)
        val tags = ArrayList<Tag>()
        for (a in doc.select(".tab-summary a[href]")) learn(a)?.let { if (it !in tags) tags += it }
        val info = ArrayList<Pair<String, String>>()
        val pills = doc.select(".mdr-ci-pill").map { it.text().trim() }.filter { it.isNotEmpty() }
        if (pills.isNotEmpty()) info += "Status" to pills.joinToString(" · ")
        var rating = -1f
        for (stat in doc.select(".mdr-ci-stat")) {
            val value = stat.selectFirst("b")?.text().orEmpty().replace("★", "").trim()
            val what = stat.selectFirst("span:not(.mdr-ci-star)")?.text().orEmpty().trim()
            if (value.isEmpty() || what.isEmpty() || what == "comments") continue
            if (stat.hasClass("is-rating")) {
                rating = value.toFloatOrNull() ?: -1f
                info += "Rating" to "$value ($what)"
            } else {
                info += what.replaceFirstChar { it.uppercase() } to value
            }
        }
        val title = seriesTitle(doc).ifEmpty { g.title }
        val gallery = g.copy(
            title = title,
            thumb = g.thumb.ifEmpty { cover(doc) },
            rating = if (rating > 0f) rating else g.rating,
            uploader = tags.firstOrNull { it.ns == "artist" }?.name.orEmpty().ifEmpty { g.uploader },
            tags = tags,
        )
        val chapters = chapters(doc, g.id, title, gallery.thumb)
        if (chapters.isEmpty()) throw SourceException("$name lists no chapters for this comic.")
        if (chapters.size > 1) {
            return GalleryDetail(gallery = gallery, tags = tags, info = info, children = chapters)
        }
        // Most comics here are a single chapter: read it directly instead of showing a folder with one entry.
        val only = chapters.first()
        val pages = chapterPages(only.id)
        info.add(0, "Length" to "${pages.size} pages")
        if (only.posted.isNotEmpty()) info += "Released" to only.posted
        return GalleryDetail(
            gallery = gallery.copy(pages = pages.size, posted = only.posted.ifEmpty { gallery.posted }),
            tags = tags,
            pageCount = pages.size,
            chunkSize = pages.size,
            firstPages = pages,
            info = info,
        )
    }

    private suspend fun chapterPages(chapterId: String): List<PageRef> {
        val doc = Jsoup.parse(Net.get("$base/porncomic/$chapterId/"), base)
        return pagesOf(doc)
    }

    private fun pagesOf(doc: Document): List<PageRef> {
        val pages = ArrayList<PageRef>()
        for (img in doc.select(".reading-content img")) {
            val url = imgUrl(img)
            if (url.isNotEmpty() && pages.none { it.ref == url }) pages += PageRef(pages.size, url)
        }
        if (pages.isEmpty()) throw SourceException("No pages were found for this chapter on $name.")
        return pages
    }

    private suspend fun chapterDetail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get(webUrl(g)), base)
        val pages = pagesOf(doc)
        val crumbs = doc.select("ol.breadcrumb li").map { it.text().trim() }.filter { it.isNotEmpty() }
        val info = ArrayList<Pair<String, String>>()
        info += "Length" to "${pages.size} pages"
        if (crumbs.size >= 2) info += "Comic" to crumbs[crumbs.size - 2]
        if (g.posted.isNotEmpty()) info += "Released" to g.posted
        return GalleryDetail(
            gallery = g.copy(
                title = g.title.ifEmpty { crumbs.lastOrNull().orEmpty() },
                thumb = g.thumb.ifEmpty { pages.first().ref },
                pages = pages.size,
            ),
            pageCount = pages.size,
            chunkSize = pages.size,
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String = page.ref

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        try {
            loadGenres()
        } catch (_: SourceException) {
            // Whatever has been learned so far still helps.
        }
        val all = known.keys.map { Tag.parse(it) }
        val out = LinkedHashSet<Tag>()
        all.filter { it.name.startsWith(q) }.sortedBy { it.name }.forEach { out += it }
        if (q.length >= 3) {
            // Characters and series (parodies) are too many to list; the site's WordPress API can search them.
            out += searchTerms("characters", "character", q)
            out += searchTerms("series", "parody", q)
        }
        all.filter { !it.name.startsWith(q) && it.name.contains(q) }.sortedBy { it.name }.forEach { out += it }
        return out.take(12)
    }

    private suspend fun searchTerms(restBase: String, ns: String, q: String): List<Tag> {
        val url = "$base/wp-json/wp/v2/$restBase".toHttpUrl().newBuilder()
            .addQueryParameter("search", q)
            .addQueryParameter("per_page", "5")
            .addQueryParameter("orderby", "count")
            .addQueryParameter("order", "desc")
            .addQueryParameter("_fields", "name,slug,count")
            .build().toString()
        return try {
            val arr = JSONArray(Net.get(url))
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { o ->
                val label = Parser.unescapeEntities(o.optString("name"), false).trim().lowercase()
                val slug = o.optString("slug")
                if (label.isEmpty() || slug.isEmpty()) null
                else {
                    known.putIfAbsent(key(ns, label), slug)
                    Tag(ns, label)
                }
            }
        } catch (_: SourceException) {
            emptyList()
        } catch (_: JSONException) {
            emptyList()
        }
    }

    override fun webUrl(g: Gallery) = "$base/porncomic/${g.id}/"
}
