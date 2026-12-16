package app.yomu

import app.yomu.data.HentaiForceSource
import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Talks to the real hentaiforce.net to check the parser still matches it. Needs internet.
 * Prints counts only, never titles.
 */
class LiveHentaiForceTest {

    @Test
    fun hentaiForce(): Unit = runBlocking {
        val s = HentaiForceSource()

        val p1 = s.list(SearchSpec(), null)
        println("hf newest: ${p1.items.size} items, next=${p1.next != null}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withCategory=${p1.items.count { it.category.isNotEmpty() }}, titled=${p1.items.count { it.title.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("hf page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next != null}")
        assertTrue(p2.items.isNotEmpty())
        // The site repeats the last gallery of one page at the top of the next (checked by hand), so one shared id is expected.
        assertTrue(overlap <= 1)

        delay(1000)
        val search = s.list(SearchSpec(text = "full color"), null)
        println("hf text search: ${search.items.size} items, next=${search.next != null}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "story arc")), sort = "popular"), null)
        println("hf tag browse: ${tagged.items.size} items, next=${tagged.next != null}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val combined = s.list(
            SearchSpec(include = listOf(Tag("tag", "story arc")), exclude = listOf(Tag("tag", "tankoubon")), language = "english"),
            null,
        )
        println("hf include + exclude + language: ${combined.items.size} items, next=${combined.next != null}")
        assertTrue(combined.items.isNotEmpty())

        delay(1000)
        val popular = s.list(SearchSpec(sort = "popular"), null)
        println("hf popular: ${popular.items.size} items, next=${popular.next != null}")
        assertTrue(popular.items.isNotEmpty())

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("hf detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "tags=${d.tags.size}, namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, " +
            "ratio=${d.firstPages.firstOrNull()?.ratio}, titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)
        assertTrue(d.firstPages.all { it.thumb?.url.orEmpty().startsWith("https://") })

        val lastChunk = (d.pageCount - 1) / d.chunkSize
        if (lastChunk > 0) {
            delay(1000)
            val last = s.pages(g, lastChunk)
            println("hf last chunk $lastChunk: ${last.size} pages")
            assertEquals(d.pageCount - 1, last.last().index)
        }

        // The last page's thumbnail is not on the gallery page, its address is worked out: check that one too.
        delay(1000)
        assertTrue(checkImage(d.firstPages.last().thumb!!.url))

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
        println("hf suggest: ${sug.size} tags, namespaces=${sug.map { it.ns }.distinct()}")
        delay(1000)
        val sug2 = s.suggest("faces")
        println("hf suggest 2: ${sug2.size} tags")
        assertTrue(sug.isNotEmpty() || sug2.isNotEmpty())
    }

    private fun checkImage(url: String): Boolean =
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            println("  image: ${r.code} $type from ${r.request.url.host}")
            r.code == 200 && type.startsWith("image/")
        }
}
