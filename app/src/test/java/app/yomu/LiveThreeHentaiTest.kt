package app.yomu

import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import app.yomu.data.ThreeHentaiSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Talks to the real 3hentai.net to check the parser still matches it. Needs internet.
 * Prints counts only, never titles.
 */
class LiveThreeHentaiTest {

    @Test
    fun threeHentai(): Unit = runBlocking {
        val s = ThreeHentaiSource()

        val p1 = s.list(SearchSpec(), null)
        println("3h newest: ${p1.items.size} items, next=${p1.next != null}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withPages=${p1.items.count { it.pages > 0 }}, withLanguage=${p1.items.count { it.language.isNotEmpty() }}, titled=${p1.items.count { it.title.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("3h page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next != null}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "full color"), null)
        println("3h text search: ${search.items.size} items, next=${search.next != null}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "full color")), sort = "popular-7d"), null)
        println("3h tag browse: ${tagged.items.size} items, next=${tagged.next != null}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val combined = s.list(
            SearchSpec(include = listOf(Tag("tag", "full color")), exclude = listOf(Tag("tag", "big breasts")), language = "english", sort = "popular"),
            null,
        )
        println("3h include + exclude + language: ${combined.items.size} items, english=${combined.items.count { it.language == "english" }}")
        assertTrue(combined.items.isNotEmpty())

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("3h detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "tags=${d.tags.size}, namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, " +
            "ratio=${d.firstPages.firstOrNull()?.ratio}, titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)

        val lastChunk = (d.pageCount - 1) / d.chunkSize
        if (lastChunk > 0) {
            delay(1000)
            val last = s.pages(g, lastChunk)
            println("3h last chunk $lastChunk: ${last.size} pages")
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

        delay(1000)
        val sug = s.suggest("full c")
        println("3h suggest: ${sug.size} tags, namespaces=${sug.map { it.ns }.distinct()}")
        assertTrue(sug.isNotEmpty())
    }

    private fun checkImage(url: String): Boolean =
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            println("  image: ${r.code} $type from ${r.request.url.host}")
            r.code == 200 && type.startsWith("image/")
        }
}
