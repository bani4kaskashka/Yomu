package app.yomu

import app.yomu.data.Net
import app.yomu.data.PururinSource
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Talks to the real pururin.me to check the parser still matches it. Needs internet.
 * Prints counts only, never titles.
 */
class LivePururinTest {

    @Test
    fun pururin(): Unit = runBlocking {
        val s = PururinSource()

        val p1 = s.list(SearchSpec(), null)
        println("pu newest: ${p1.items.size} items, next=${p1.next != null}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withPages=${p1.items.count { it.pages > 0 }}, withLanguage=${p1.items.count { it.language.isNotEmpty() }}, " +
            "withCategory=${p1.items.count { it.category.isNotEmpty() }}, rated=${p1.items.count { it.rating >= 0 }}, titled=${p1.items.count { it.title.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("pu page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next != null}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "neighbor"), null)
        println("pu text search: ${search.items.size} items, next=${search.next != null}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "full color")), sort = "most-popular"), null)
        println("pu tag browse: ${tagged.items.size} items, next=${tagged.next != null}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val combined = s.list(SearchSpec(include = listOf(Tag("tag", "full color")), exclude = listOf(Tag("language", "english"))), null)
        println("pu include + exclude: ${combined.items.size} items, english=${combined.items.count { it.language == "english" }}")
        assertTrue(combined.items.isNotEmpty())
        assertEquals(0, combined.items.count { it.language == "english" })

        delay(1000)
        val english = s.list(SearchSpec(language = "english", sort = "highest-rated"), null)
        println("pu language filter: ${english.items.size} items, english=${english.items.count { it.language == "english" }}")
        assertTrue(english.items.isNotEmpty())

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("pu detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "tags=${d.tags.size}, namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, " +
            "alt=${d.altTitle.isNotEmpty()}, titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)
        assertTrue(d.tags.isNotEmpty())

        val lastChunk = (d.pageCount - 1) / d.chunkSize
        if (lastChunk > 0) {
            delay(1000)
            val last = s.pages(g, lastChunk)
            println("pu last chunk $lastChunk: ${last.size} pages")
            assertEquals(d.pageCount - 1, last.last().index)
        }

        for (page in listOf(d.firstPages.first(), d.firstPages.last())) {
            delay(1000)
            var ok = checkImage(s.image(d.gallery, page, 0))
            if (!ok) {
                delay(1000)
                ok = checkImage(s.image(d.gallery, page, 1))
            }
            assertTrue(ok)
        }

        // The reader page route, used when the first guess fails.
        delay(1000)
        assertTrue(checkImage(s.image(d.gallery, d.firstPages.last(), 1)))

        // A tag seen on a gallery page opens without another lookup.
        delay(1000)
        val fromDetail = s.list(SearchSpec(include = listOf(d.tags.first())), null)
        println("pu tag from detail (${d.tags.first().ns}): ${fromDetail.items.size} items")
        assertTrue(fromDetail.items.isNotEmpty())

        delay(1000)
        val sug = s.suggest("full c")
        println("pu suggest: ${sug.size} tags, namespaces=${sug.map { it.ns }.distinct()}")
        assertTrue(sug.isNotEmpty())
    }

    private fun checkImage(url: String): Boolean =
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            println("  image: ${r.code} $type from ${r.request.url.host}")
            r.code == 200 && type.startsWith("image/")
        }
}
