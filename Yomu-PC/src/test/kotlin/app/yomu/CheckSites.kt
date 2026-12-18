package app.yomu

import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Source
import app.yomu.ui.allSourceGroups
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jetbrains.skia.Image
import kotlin.system.exitProcess

/**
 * Talks to the real sites to check that every site reader still matches its site. Needs internet.
 * For each site: a listing, a search, one gallery, and the first picture of it. Prints counts only, never titles.
 * Run: gradlew checkSites            (every site)
 *      gradlew checkSites -Psites=eh,nh   (only these ids)
 */
fun main(args: Array<String>) {
    val only = args.firstOrNull().orEmpty().split(',').filter { it.isNotBlank() }
    val sources = allSourceGroups().flatMap { it.sources }.filter { only.isEmpty() || it.id in only }
    var failed = 0
    runBlocking {
        for (s in sources) {
            val line = try {
                checkSite(s)
            } catch (e: Exception) {
                failed++
                "FAILED  ${e.javaClass.simpleName}: ${e.message?.take(120)}"
            }
            println("%-18s %s".format(s.name, line))
            delay(1000)
        }
    }
    println(if (failed == 0) "All ${sources.size} sites answered." else "$failed of ${sources.size} sites failed.")
    exitProcess(if (failed == 0) 0 else 1)
}

private suspend fun checkSite(s: Source): String {
    val out = StringBuilder()
    val listing = s.list(SearchSpec(sort = s.sorts.first().id), null)
    out.append("list ${listing.items.size}")
    if (listing.items.isEmpty()) throw IllegalStateException("the listing is empty")
    delay(1000)

    val searchSort = s.sorts.first { it.usesQuery }.id
    val found = runCatching { s.list(SearchSpec(text = "love", sort = searchSort), null).items.size }
    out.append(", search ${found.getOrNull() ?: "failed"}")
    delay(1000)

    // Walk down through albums that only hold other albums until there is something to read.
    var detail = s.detail(listing.items.first())
    var depth = 0
    while (detail.isFolder && depth < 5) {
        delay(1000)
        detail = s.detail(detail.children.first())
        depth++
    }
    out.append(", gallery ${detail.pageCount} pages, ${detail.tags.size} tags, ${detail.firstPages.count { it.thumb != null }} thumbs")
    if (detail.links.isNotEmpty()) out.append(", links ${detail.links.map { it.role }}")
    if (detail.pageCount == 0) throw IllegalStateException("$out, but no pages")
    delay(1000)

    val ref = detail.firstPages.firstOrNull() ?: s.pages(detail.gallery, 0).first()
    val url = s.image(detail.gallery, ref, 0)
    delay(1000)
    val (code, type, bytes) = withContext(Dispatchers.IO) {
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            Triple(r.code, r.header("Content-Type").orEmpty(), r.body?.bytes() ?: ByteArray(0))
        }
    }
    val size = runCatching { Image.makeFromEncoded(bytes).use { "${it.width}x${it.height}" } }.getOrElse { "CANNOT BE SHOWN (${it.javaClass.simpleName})" }
    out.append(", picture $code $type ${bytes.size / 1024} KB $size")
    if (code != 200 || !type.startsWith("image/")) throw IllegalStateException(out.toString())
    return out.toString()
}
