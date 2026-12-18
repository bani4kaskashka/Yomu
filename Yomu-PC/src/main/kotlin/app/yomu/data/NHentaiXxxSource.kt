package app.yomu.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * nhentai.xxx (its own site, not nhentai.net): server-rendered pages. A gallery id is the number in /g/<id>/.
 * The gallery page carries everything needed to build every picture URL: the image server, the folder
 * and a table with each page's file type and size.
 */
class NHentaiXxxSource : Source {
    override val id = "nx"
    override val name = "nhentai.xxx"
    private val base = "https://nhentai.xxx"

    override val sorts = listOf(
        SortOption("new", "Newest"),
        SortOption("popular", "Popular"),
    )
    override val languages = listOf("english", "japanese", "chinese")
    override val supportsExclude = false

    private val listingSections = setOf("tag", "artist", "parody", "character", "group", "language", "category")
    private val galleryHref = Regex("/g/(\\d+)/?$")
    private val pageParam = Regex("[?&]page=(\\d+)")
    private val pageTable = Regex("g_th\\s*=\\s*\\\$\\.parseJSON\\('(.*?)'\\)")
    private val imageDir = Regex("(https?:)?//[^/\"']+/[^/\"']+/[^/\"']+/")
    private val extensions = mapOf("j" to "jpg", "p" to "png", "b" to "bmp", "g" to "gif", "w" to "webp")
    private val languageIds = mapOf("1" to "english", "2" to "japanese", "3" to "chinese")

    /** "ns:name" to the slug used in the site's listing URLs. */
    private val slugs = ConcurrentHashMap<String, String>()
    private val tagLists = ConcurrentHashMap<String, List<Tag>>()

    private fun key(ns: String, name: String) = "$ns:${name.trim().lowercase()}"

    private fun slugify(s: String) = s.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun nsOf(t: Tag) = if (t.ns in listingSections) t.ns else "tag"

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        val page = cursor?.toIntOrNull() ?: 1
        val popular = spec.sort == "popular"
        val text = spec.text.trim()
        val tag = spec.include.firstOrNull()
        val section = when {
            text.isNotEmpty() -> null
            tag != null -> {
                val ns = nsOf(tag)
                val slug = slugs[key(ns, tag.name)] ?: slugify(tag.name)
                if (slug.isEmpty()) throw SourceException("nhentai.xxx cannot browse the tag \"${tag.name}\".")
                "/$ns/$slug/"
            }
            spec.language.isNotEmpty() -> "/language/${slugify(spec.language)}/"
            else -> ""
        }
        val url = when {
            section == null -> "$base/search/".toHttpUrl().newBuilder()
                .addQueryParameter("key", text)
                .apply { if (popular) addQueryParameter("sort", "popular") }
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
            section.isEmpty() -> if (page > 1 && !popular) "$base/?page=$page" else "$base/"
            else -> base + section + (if (popular) "popular/" else "") + (if (page > 1) "?page=$page" else "")
        }
        val doc = Jsoup.parse(Net.get(url), base)
        val boxes = doc.select("div.galleries_box")
        if (section != null && section.isEmpty()) {
            // Home page: a short "popular now" block sits above the newest uploads on the first page.
            if (popular) {
                val block = if (boxes.size > 1) boxes.first() else null
                return ListPage(if (block != null) parseCards(block) else emptyList(), null)
            }
            val newest = boxes.last()
            val items = if (newest != null) parseCards(newest) else parseCards(doc)
            return ListPage(items, if (items.isNotEmpty() && hasPage(doc, page + 1)) (page + 1).toString() else null)
        }
        val items = parseCards(doc)
        return ListPage(items, if (items.isNotEmpty() && hasPage(doc, page + 1)) (page + 1).toString() else null)
    }

    private fun hasPage(doc: Document, wanted: Int): Boolean =
        doc.select("ul.pagination a[href]").any { a ->
            val n = pageParam.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
            n != null && n >= wanted
        }

    private fun parseCards(scope: Element): List<Gallery> {
        val out = LinkedHashMap<String, Gallery>()
        for (card in scope.select("div.gallery_item")) {
            val a = card.select("a[href]").firstOrNull { galleryHref.containsMatchIn(it.attr("href")) } ?: continue
            val gid = galleryHref.find(a.attr("href"))?.groupValues?.get(1) ?: continue
            val img = card.selectFirst("img")
            val src = img?.attr("data-src").orEmpty().ifEmpty { img?.attr("src").orEmpty() }
            val language = card.attr("data-languages").split(' ').firstNotNullOfOrNull { languageIds[it] }.orEmpty()
            out.putIfAbsent(
                gid,
                Gallery(
                    sourceId = id,
                    id = gid,
                    title = card.selectFirst(".caption")?.text().orEmpty().ifEmpty { a.attr("title") }.ifEmpty { img?.attr("alt").orEmpty() },
                    thumb = absolute(src),
                    language = language,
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

    override suspend fun detail(g: Gallery): GalleryDetail {
        val html = Net.get("$base/g/${g.id}/")
        val doc = Jsoup.parse(html, base)
        val h1 = doc.selectFirst(".info h1") ?: doc.selectFirst("h1")
        val title = h1?.text().orEmpty().ifEmpty { g.title }
        val alt = h1?.nextElementSibling()?.takeIf { it.tagName() == "h2" }?.text().orEmpty()

        val tags = ArrayList<Tag>()
        for (a in doc.select("li.tags a.tag_btn[href]")) {
            val parts = a.attr("href").substringBefore('?').trim('/').split('/')
            if (parts.size != 2 || parts[0] !in listingSections) continue
            val value = (a.selectFirst(".tag_name")?.text() ?: a.ownText()).trim().lowercase()
            if (value.isEmpty()) continue
            val tag = Tag(parts[0], value)
            slugs[key(tag.ns, tag.name)] = parts[1]
            if (tag !in tags) tags += tag
        }

        val coverSrc = doc.selectFirst(".cover img")?.let { it.attr("data-src").ifEmpty { it.attr("src") } }.orEmpty()
        val server = doc.selectFirst("#load_server")?.attr("value").orEmpty()
        val dir = doc.selectFirst("#load_dir")?.attr("value").orEmpty()
        val folder = doc.selectFirst("#load_id")?.attr("value").orEmpty()
        // Folder that holds the pictures, e.g. https://i5.nhentaimg.com/018/abcdef/
        val root = if (server.isNotEmpty() && dir.isNotEmpty() && folder.isNotEmpty()) {
            "https://i$server.nhentaimg.com/$dir/$folder/"
        } else {
            imageDir.find(coverSrc)?.value?.let { absolute(it) }.orEmpty()
        }
        if (root.isEmpty()) throw SourceException("Could not read this gallery page.")

        var full: JSONObject? = null
        var small: JSONObject? = null
        pageTable.find(html)?.groupValues?.get(1)?.let { raw ->
            try {
                val table = JSONObject(raw)
                full = table.optJSONObject("fl")
                small = table.optJSONObject("th")
            } catch (_: Exception) {
            }
        }
        val count = doc.selectFirst("#load_pages")?.attr("value")?.toIntOrNull()
            ?: full?.length()
            ?: doc.select("#thumbs_append .gt_th").size
        if (count <= 0) throw SourceException("This gallery has no pages.")

        val pages = (1..count).map { n ->
            // Table entries look like "w,1280,1790": file type, width, height.
            val f = full?.optString(n.toString()).orEmpty().split(',')
            val t = small?.optString("${n}t").orEmpty().split(',')
            val fw = f.getOrNull(1)?.toIntOrNull() ?: 0
            val fh = f.getOrNull(2)?.toIntOrNull() ?: 0
            PageRef(
                index = n - 1,
                ref = "$root$n.${extensions[f[0]] ?: "jpg"}",
                thumb = Thumb("$root${n}t.${extensions[t[0]] ?: "jpg"}", w = t.getOrNull(1)?.toIntOrNull() ?: 0, h = t.getOrNull(2)?.toIntOrNull() ?: 0),
                ratio = if (fw > 0 && fh > 0) fw.toFloat() / fh else 0f,
            )
        }

        val info = ArrayList<Pair<String, String>>()
        info += "Length" to "$count pages"
        val gallery = g.copy(
            title = title,
            thumb = g.thumb.ifEmpty { absolute(coverSrc) },
            category = tags.firstOrNull { it.ns == "category" }?.name ?: g.category,
            language = tags.firstOrNull { it.ns == "language" && it.name != "translated" && it.name != "rewrite" }?.name ?: g.language,
            pages = count,
            tags = tags,
        )
        return GalleryDetail(
            gallery = gallery,
            altTitle = alt.takeIf { it != title }.orEmpty(),
            tags = tags,
            pageCount = count,
            chunkSize = count,
            firstPages = pages,
            info = info,
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> = emptyList()

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String {
        if (attempt == 0) return page.ref
        // The built URL did not load: read the real one from the page's reader page.
        val doc = Jsoup.parse(Net.get("$base/g/${g.id}/${page.index + 1}/"), base)
        val img = doc.selectFirst("#fimg") ?: throw SourceException("Could not find the picture on the page.")
        return absolute(img.attr("data-src").ifEmpty { img.attr("src") }).ifEmpty { page.ref }
    }

    /** Tags of one page of the site's tag index: "popular" or a first letter. */
    private suspend fun tagList(which: String): List<Tag> {
        tagLists[which]?.let { return it }
        val list = try {
            val doc = Jsoup.parse(Net.get("$base/tags/$which/"), base)
            doc.select("a.tag_btn[href^=/tag/]").mapNotNull { a ->
                val slug = a.attr("href").trim('/').substringAfter('/')
                val tagName = (a.selectFirst(".tag_name")?.text() ?: a.ownText()).trim().lowercase()
                if (slug.isEmpty() || tagName.isEmpty()) return@mapNotNull null
                slugs.putIfAbsent(key("tag", tagName), slug)
                Tag("tag", tagName)
            }
        } catch (_: Exception) {
            return emptyList()
        }
        if (list.isNotEmpty()) tagLists[which] = list
        return list
    }

    override suspend fun suggest(text: String): List<Tag> {
        val q = Tag.parse(text).name
        if (q.isEmpty()) return emptyList()
        var pool = tagList("popular")
        val first = q[0]
        if (pool.none { it.name.startsWith(q) } && first in 'a'..'z') pool = pool + tagList(first.uppercaseChar().toString())
        return pool.distinct()
            .filter { it.name.contains(q) }
            .sortedWith(compareBy({ !it.name.startsWith(q) }, { it.name.length }, { it.name }))
            .take(12)
    }

    override fun webUrl(g: Gallery) = "$base/g/${g.id}/"
}
