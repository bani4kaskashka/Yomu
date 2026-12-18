package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.util.concurrent.ConcurrentHashMap

/**
 * hdporncomics.com: a WordPress site whose listings, search and comic pages are plain HTML.
 * A gallery id is the comic's slug (the path of its page).
 *
 * Tags are browsed in two ways. A single tag whose listing page we have already seen linked is opened by that path
 * (/tag/x/, /artist/x/ ...). Everything else goes through the site's own filter form, which wants numeric term ids
 * (tag_id[]=1&tag_id_ex[]=2); those come from the term lists the filter dialog itself loads.
 */
class HdPornComicsSource : Source {
    override val id = "hdp"
    override val name = "HD Porn Comics"
    private val base = "https://hdporncomics.com"

    override val sorts = listOf(
        SortOption("date", "Newest"),
        SortOption("hotness", "Hot"),
        SortOption("view", "Most viewed"),
        SortOption("likes", "Most liked"),
        SortOption("favorites", "Most favorited"),
        SortOption("comments", "Most commented"),
        SortOption("images", "Most pages"),
        SortOption("random", "Random"),
    )
    override val supportsExclude = true

    private class Term(val param: String, val id: Int)

    /** "ns:name" to the listing path of that tag, learned from the tag links on pages we have loaded. */
    private val paths = ConcurrentHashMap<String, String>()

    /** Term lists by endpoint ("tags", "artist", ...): lowercase name to term. */
    private val terms = ConcurrentHashMap<String, Map<String, Term>>()

    private fun key(t: Tag) = "${t.ns}:${t.name.trim().lowercase()}"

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

    private fun endpoint(ns: String) = when (ns) {
        "artist" -> "artist"
        "group" -> "groups"
        "character" -> "characters"
        "category" -> "category"
        else -> "tags"
    }

    private suspend fun termList(endpoint: String): Map<String, Term> {
        terms[endpoint]?.let { return it }
        val out = HashMap<String, Term>()
        val body = Net.get("$base/api/v1/taxonomy/$endpoint/terms")
        try {
            // The answer wraps the real list in a string: {"jsonData":"[...]"} or {"jsonData":"{\"0\":{...}}"}.
            val raw = JSONObject(body).optString("jsonData").trim()
            if (raw.startsWith("[")) {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) addTerm(out, arr.optJSONObject(i))
            } else if (raw.startsWith("{")) {
                val obj = JSONObject(raw)
                for (k in obj.keys()) addTerm(out, obj.optJSONObject(k))
            }
        } catch (_: Exception) {
            // An unreadable list is treated as an empty one.
        }
        if (out.isNotEmpty()) terms[endpoint] = out
        return out
    }

    private fun addTerm(out: HashMap<String, Term>, o: JSONObject?) {
        if (o == null) return
        val name = Parser.unescapeEntities(o.optString("name"), false).trim().lowercase()
        val termId = o.optInt("id", 0)
        val param = o.optString("tax")
        if (name.isNotEmpty() && termId > 0 && param.isNotEmpty()) out.putIfAbsent(name, Term(param, termId))
    }

    /** [load] false means: do not download one of the big lists (artists, characters) just for this tag. */
    private suspend fun resolve(t: Tag, load: Boolean): Term? {
        val ep = endpoint(t.ns)
        val name = t.name.trim().lowercase()
        if (name.isEmpty()) return null
        if (!load && (ep == "artist" || ep == "characters") && terms[ep] == null) return null
        return termList(ep)[name]
    }

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val sort = spec.sort.ifEmpty { "date" }
        var words = spec.text.trim()
        val single = spec.include.singleOrNull()
        val path = if (words.isEmpty() && spec.exclude.isEmpty() && single != null) paths[key(single)] else null
        val url = (base + (path ?: "/") + (if (page > 1) "page/$page/" else "")).toHttpUrl().newBuilder()
        if (path == null) {
            for (t in spec.include) {
                val term = resolve(t, true)
                if (term != null) url.addQueryParameter("${term.param}[]", term.id.toString())
                else words = (words + " " + t.name.trim()).trim()
            }
            for (t in spec.exclude) {
                val term = try {
                    resolve(t, false)
                } catch (_: SourceException) {
                    null
                }
                if (term != null) url.addQueryParameter("${term.param}_ex[]", term.id.toString())
            }
            if (words.isNotEmpty()) {
                url.addQueryParameter("s", words)
                url.addQueryParameter("s_extra[]", "title")
                url.addQueryParameter("s_extra[]", "taxonomy")
            }
        }
        if (sort != "date") url.addQueryParameter("sort", sort)
        val doc = Jsoup.parse(Net.get(url.build().toString()), base)
        val items = parseCards(doc)
        val more = doc.selectFirst("a.next.page-numbers") != null
        return ListPage(items, if (items.isNotEmpty() && more) (page + 1).toString() else null)
    }

    private fun parseCards(doc: Document): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (box in doc.select("div.comic-image")) {
            val card = box.parent() ?: continue
            // Manhwa and other post types have their own page layouts; only plain comics are read here.
            if (card.classNames().any { it.startsWith("type-") } && !card.hasClass("type-post")) continue
            val a = box.selectFirst("a[href]") ?: continue
            val slug = slugOf(a.attr("href")) ?: continue
            val tags = ArrayList<Tag>()
            for (link in card.select("a[rel=tag]")) learn(link, false)?.let { if (it !in tags) tags += it }
            val age = box.selectFirst("span")?.text().orEmpty().trim()
            val count = Regex("([\\d,]+)\\s+Images", RegexOption.IGNORE_CASE).find(card.text())
                ?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: 0
            out.putIfAbsent(
                slug,
                Gallery(
                    sourceId = id,
                    id = slug,
                    title = card.selectFirst("h2")?.text().orEmpty().trim().ifEmpty { a.selectFirst("img")?.attr("alt").orEmpty() },
                    thumb = imgUrl(a.selectFirst("img")),
                    pages = count,
                    posted = if (age.isEmpty() || age.endsWith("ago")) age else "$age ago",
                    uploader = tags.firstOrNull { it.ns == "artist" }?.name.orEmpty(),
                    tags = tags,
                ),
            )
        }
        return out.values.toList()
    }

    /** The comic's slug from a link to it, or null when the link is not a plain comic page. */
    private fun slugOf(href: String): String? {
        val u = abs(href)
        if (!u.startsWith("$base/")) return null
        val slug = u.removePrefix(base).substringBefore('?').substringBefore('#').trim('/')
        return slug.takeIf { it.isNotEmpty() && !it.contains('/') }
    }

    /** Turns a tag link into a Tag and remembers where its listing lives. */
    private fun learn(a: Element, parody: Boolean): Tag? {
        val u = abs(a.attr("href"))
        if (!u.startsWith("$base/")) return null
        val path = u.removePrefix(base).substringBefore('?').substringBefore('#')
        val ns = when {
            path.startsWith("/artist/") -> "artist"
            path.startsWith("/p_group/") -> "group"
            path.startsWith("/pcharacter/") -> "character"
            path.startsWith("/category/") -> "category"
            path.startsWith("/tag/") -> if (parody) "parody" else "tag"
            else -> return null
        }
        val label = a.text().trim().lowercase()
        if (label.isEmpty()) return null
        val tag = Tag(ns, label)
        paths[key(tag)] = if (path.endsWith("/")) path else "$path/"
        return tag
    }

    override suspend fun detail(g: Gallery): GalleryDetail {
        val doc = Jsoup.parse(Net.get(webUrl(g)), base)
        val tags = ArrayList<Tag>()
        for (label in doc.select("span.text-gray-400")) {
            val row = label.parent() ?: continue
            val parody = label.text().trim().startsWith("Parod", ignoreCase = true)
            for (a in row.select("a[rel=tag]")) learn(a, parody)?.let { if (it !in tags) tags += it }
        }
        val links = doc.select(".my-gallery a[itemprop=contentUrl][href]").ifEmpty { doc.select("a[itemprop=contentUrl][href]") }
        val pages = ArrayList<PageRef>()
        for (a in links) {
            val full = abs(a.attr("href"))
            if (full.isEmpty()) continue
            val th = imgUrl(a.selectFirst("img"))
            val size = a.attr("data-size").lowercase().split('x')
            val w = size.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
            val h = size.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
            pages += PageRef(
                index = pages.size,
                ref = full,
                thumb = if (th.isNotEmpty()) Thumb(th) else null,
                ratio = if (w > 0 && h > 0) w.toFloat() / h else 0f,
            )
        }
        if (pages.isEmpty()) throw SourceException("No pages were found for this comic on $name.")
        val posted = doc.selectFirst(".postDate")?.text().orEmpty().trim()
        val info = ArrayList<Pair<String, String>>()
        info += "Length" to "${pages.size} pages"
        if (posted.isNotEmpty()) info += "Uploaded" to posted
        val gallery = g.copy(
            title = doc.selectFirst("h1")?.text().orEmpty().trim().ifEmpty { g.title },
            thumb = g.thumb.ifEmpty { pages.first().thumb?.url.orEmpty() },
            category = tags.firstOrNull { it.ns == "category" }?.name.orEmpty().ifEmpty { g.category },
            pages = pages.size,
            posted = posted.ifEmpty { g.posted },
            uploader = tags.firstOrNull { it.ns == "artist" }?.name.orEmpty().ifEmpty { g.uploader },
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

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String = page.ref

    override suspend fun suggest(text: String): List<Tag> {
        val q = text.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val tagNames = try {
            termList("tags").keys
        } catch (_: SourceException) {
            emptySet<String>()
        }
        val categoryNames = try {
            termList("category").keys
        } catch (_: SourceException) {
            emptySet<String>()
        }
        val out = LinkedHashSet<Tag>()
        tagNames.filter { it.startsWith(q) }.sorted().forEach { out += Tag("tag", it) }
        categoryNames.filter { it.contains(q) }.sorted().forEach { out += Tag("category", it) }
        // Artists, groups and characters we have come across so far.
        paths.keys.map { Tag.parse(it) }.filter { it.ns != "tag" && it.ns != "category" && it.name.contains(q) }
            .sortedBy { it.name }.forEach { out += it }
        tagNames.filter { !it.startsWith(q) && it.contains(q) }.sorted().forEach { out += Tag("tag", it) }
        return out.take(12)
    }

    override fun webUrl(g: Gallery) = "$base/${g.id}/"
}
