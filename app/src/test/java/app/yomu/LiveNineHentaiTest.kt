package app.yomu

import app.yomu.data.Net
import app.yomu.data.NineHentaiSource
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Talks to 9hentai.so to check the source still matches it. Needs internet. Prints counts only, never titles. */
class LiveNineHentaiTest {

    @Test
    fun nineHentai(): Unit = runBlocking {
        val s = NineHentaiSource()

        val p1 = s.list(SearchSpec(), null)
        println("9h newest: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "titled=${p1.items.count { it.title.isNotEmpty() }}, withPages=${p1.items.count { it.pages > 0 }}, withTags=${p1.items.count { it.tags.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("9h page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "english"), null)
        println("9h search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        // The tag ids are not known yet, so this also exercises the tag lookup.
        val include = Tag("tag", "full color")
        val exclude = Tag("tag", "full censorship")
        val tagged = s.list(SearchSpec(include = listOf(include), exclude = listOf(exclude), sort = "views", minPages = 10, maxPages = 60), null)
        println("9h tag browse: ${tagged.items.size} items, next=${tagged.next}, withIncluded=${tagged.items.count { include in it.tags }}, " +
            "withExcluded=${tagged.items.count { exclude in it.tags }}, inPageRange=${tagged.items.count { it.pages in 10..60 }}")
        assertTrue(tagged.items.isNotEmpty())
        assertTrue(tagged.items.all { include in it.tags })
        assertTrue(tagged.items.none { exclude in it.tags })
        assertTrue(tagged.items.all { it.pages in 10..60 })

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("9h detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)
        assertTrue(s.pages(d.gallery, 1).isEmpty())

        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.last(), 0))
        delay(1000)
        checkImage(d.firstPages.last().thumb!!.url)

        delay(1000)
        val sug = s.suggest("full c")
        println("9h suggest: ${sug.size} tags, first=${sug.firstOrNull()?.label}")
        assertTrue(sug.isNotEmpty())
    }

    private fun checkImage(url: String) {
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            println("  image: ${r.code} $type from ${r.request.url.host}")
            assertEquals(200, r.code)
            assertTrue(type.startsWith("image/"))
        }
    }
}
