package app.yomu.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * eggporncomics.com: plain HTML listings, one page per comic with every page thumbnail on it.
 * A gallery id is "number/slug", the part after /comics/.
 *
 * Tag and category listings live at /comics-tag/<number>/<slug> and /category/<number>/<slug>. The number cannot be
 * guessed from the name, so tags are remembered as they turn up on loaded pages; a tag not seen yet is searched as text.
 */
class EggPornComicsSource : Source {
    override val id = "egg"
    override val name = "Egg Porn Comics"
    private val base = "https://eggporncomics.com"

    override val sorts = listOf(SortOption("date", "Newest"))
    override val supportsExclude = false
    override val coverRatio = 0.75f

    /** "ns:name" to "number/slug". The site's categories are few and fixed, so they are known from the start. */
    private val known = ConcurrentHashMap<String, String>().apply {
        listOf(
            "7/3d-comics", "1/anime-comics", "2/cartoon", "6/dickgirls-shemale", "19/doujinshi", "4/furry", "3/games-comics",
            "10/hentai-manga", "14/interracial", "11/milf", "15/mindcontrol", "12/western", "8/yaoi-and-gay", "9/yuri-and-lesbian",
        ).forEach { put("category:" + it.substringAfter('/').replace('-', ' '), it) }
    }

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
            if (v.isNotEmpty()) return v
        }
        val set = img.attr("data-srcset").ifEmpty { img.attr("srcset") }
        return abs(set.split(',').firstOrNull().orEmpty().trim().substringBefore(' '))
    }

    /** Where the tag's listing lives ("comics-tag/42/x" or "category/1/x"), if we know it. */
    private fun listing(t: Tag): String? {
        val name = t.name.trim().lowercase()
        if (t.ns == "category") return known[key("category", name)]?.let { "category/$it" }
        known[key("tag", name)]?.let { return "comics-tag/$it" }
        // A tag typed without a namespace may also be one of the categories.
        if (t.ns.isEmpty()) known[key("category", name)]?.let { return "category/$it" }
        return null
    }

    /** The site's own search box turns the words into a slug the same way. */
    private fun searchSlug(words: String) = words.trim().lowercase().replace(Regex("[^a-z0-9-]"), "-").trim('-')

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val text = spec.text.trim()
        val single = spec.include.singleOrNull()
        val path = if (text.isEmpty() && single != null) listing(single) else null
        val words = (listOf(text) + spec.include.map { it.name.trim() }).filter { it.isNotEmpty() }.joinToString(" ")
        val slug = searchSlug(words)
        val target = when {
            path != null -> "$base/$path"
            slug.isNotEmpty() -> "$base/search/$slug"
            else -> "$base/latest-comics"
        }
        val doc = Jsoup.parse(Net.get("$target?page=$page"), base)
        learn(doc)
        val items = parseCards(doc)
        val more = doc.selectFirst("li.next:not(.disabled) a[href]") != null
        return ListPage(items, if (items.isNotEmpty() && more) (page + 1).toString() else null)
    }

    private val comicLink = Regex("/comics/(\\d+/[^/?#]+)")
    private val tagLink = Regex("/(comics-tag|category)/(\\d+/[^/?#]+)")

    private fun parseCards(doc: Document): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (box in doc.select("div.preview")) {
            val a = box.selectFirst("a[href*=/comics/]") ?: continue
            // Page thumbnails on a comic's own page use the same box but link to the reader.
            val href = a.attr("href")
            if (href.contains("per-page=")) continue
            val gid = comicLink.find(href)?.groupValues?.get(1) ?: continue
            val title = a.selectFirst(".name")?.text().orEmpty().trim()
            if (title.isEmpty()) continue
            val count = Regex("(\\d+)").find(box.selectFirst("li.dur")?.text().orEmpty())?.value?.toIntOrNull() ?: 0
            val posted = box.selectFirst("li:has(i.fa-upload)")?.text().orEmpty().trim()
            out.putIfAbsent(
                gid,
                Gallery(
                    sourceId = id,
                    id = gid,
                    title = title,
                    thumb = imgUrl(a.selectFirst("img")),
                    pages = count,
                    posted = posted,
                ),
            )
        }
        return out.values.toList()
    }

    /** Remembers every tag and category link on the page. */
    private fun learn(doc: Document) {
        for (a in doc.select("a[href*=/comics-tag/], a[href*=/category/]")) tagOf(a)
    }

    private fun tagOf(a: Element): Tag? {
        val m = tagLink.find(a.attr("href")) ?: return null
        val ns = if (m.groupValues[1] == "category") "category" else "tag"
        val ref = m.groupValues[2]
        // The slug is the dependable name; link texts in the "popular" lists are decorated search phrases.
        val name = ref.substringAfter('/').replace('-', ' ').trim().lowercase()
        if (name.isEmpty()) return null
        known.putIfAbsent(key(ns, name), ref)
        return Tag(ns, name)
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get(webUrl(g)), base)
        learn(doc)
        val tags = ArrayList<Tag>()
        for (a in doc.select("div.links a[href]")) tagOf(a)?.let { if (it !in tags) tags += it }
        val pages = ArrayList<PageRef>()
        for (a in doc.select("div.preview a[href*=per-page=1]")) {
            val th = imgUrl(a.selectFirst("img"))
            if (th.isEmpty()) continue
            // The full picture has the thumbnail's name without the "thumb300_" prefix.
            val full = th.substringBeforeLast('/') + "/" + th.substringAfterLast('/').replace(Regex("^thumb\\d*_"), "")
            val w = a.selectFirst("img")?.attr("width")?.toIntOrNull() ?: 0
            val h = a.selectFirst("img")?.attr("height")?.toIntOrNull() ?: 0
            pages += PageRef(pages.size, full, Thumb(th, w = w, h = h))
        }
        if (pages.isEmpty()) throw SourceException("No pages were found for this comic on $name.")
        val meta = doc.selectFirst("div.info div.meta")
        val posted = meta?.selectFirst("li:has(i.fa-upload)")?.text().orEmpty().trim()
        val info = ArrayList<Pair<String, String>>()
        info += "Length" to "${pages.size} pages"
        if (posted.isNotEmpty()) info += "Uploaded" to posted
        val gallery = g.copy(
            title = doc.selectFirst("h1")?.text().orEmpty().trim().ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { pages.first().thumb?.url.orEmpty() },
            category = tags.firstOrNull { it.ns == "category" }?.name.orEmpty().ifEmpty { g.category },
            pages = pages.size,
            posted = posted.ifEmpty { g.posted },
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
        if (attempt == 0) return page.ref
        // The guessed address failed: ask the site's one-page reader for the real one.
        val doc = Jsoup.parse(Net.get("${webUrl(g)}?page=${page.index + 1}&per-page=1"), base)
        val real = doc.select("img[src*=/images/postImg/]").map { abs(it.attr("src")) }
            .firstOrNull { !it.substringAfterLast('/').startsWith("thumb") }
        return real ?: page.ref
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        if (known.keys.none { it.startsWith("tag:") }) {
            try {
                // The newest listing carries a list of popular tags.
                learn(Jsoup.parse(Net.get("$base/latest-comics"), base))
            } catch (_: SourceException) {
                // Suggestions are optional; the categories are still there.
            }
        }
        val all = known.keys.map { Tag.parse(it) }
        return (all.filter { it.name.startsWith(q) }.sortedBy { it.name } + all.filter { !it.name.startsWith(q) && it.name.contains(q) }.sortedBy { it.name })
            .take(12)
    }

    override fun webUrl(g: Gallery) = "$base/comics/${g.id}"
}
