package app.yomu

import app.yomu.data.DoujinsSource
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
 * Talks to the real doujins.com to check the parser still matches it. Needs internet.
 * Prints counts only, never titles.
 */
class LiveDoujinsTest {

    @Test
    fun doujins(): Unit = runBlocking {
        val s = DoujinsSource()

        val p1 = s.list(SearchSpec(), null)
        println("dj newest: ${p1.items.size} items, next=${p1.next != null}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withPages=${p1.items.count { it.pages > 0 }}, withTags=${p1.items.count { it.tags.isNotEmpty() }}, rated=${p1.items.count { it.rating >= 0 }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("dj page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next != null}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "love"), null)
        println("dj search: ${search.items.size} items, next=${search.next != null}, thumbs=${search.items.count { it.thumb.startsWith("https://") }}")
        assertTrue(search.items.isNotEmpty())
        delay(1000)
        val search2 = s.list(SearchSpec(text = "love"), search.next)
        println("dj search page 2: ${search2.items.size} items, overlap=${search2.items.count { a -> search.items.any { it.id == a.id } }}")
        assertTrue(search2.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "big breasts")), sort = "views"), null)
        println("dj tag: ${tagged.items.size} items, next=${tagged.next != null}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val top = s.list(SearchSpec(sort = "week"), null)
        println("dj top this week: ${top.items.size} items")
        assertTrue(top.items.isNotEmpty())

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("dj detail: pages=${d.pageCount}, listed=${g.pages}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, " +
            "thumbs=${d.firstPages.count { it.thumb?.url?.startsWith("https://") == true }}, titled=${d.gallery.title.isNotEmpty()}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)
        assertEquals(d.pageCount - 1, d.firstPages.last().index)

        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.last(), 0))

        for (ns in listOf("artist", "parody")) {
            val t = d.tags.firstOrNull { it.ns == ns } ?: continue
            delay(1000)
            val list = s.list(SearchSpec(include = listOf(t)), null)
            println("dj browse the $ns of the gallery: ${list.items.size} items, next=${list.next != null}")
            assertTrue(list.items.isNotEmpty())
        }

        delay(1000)
        val sug = s.suggest("big")
        println("dj suggest: ${sug.size} tags")
        assertTrue(sug.isNotEmpty())
    }

    private fun checkImage(url: String) {
        assertTrue(url.startsWith("https://"))
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            println("  image: ${r.code} $type from ${r.request.url.host}")
            assertTrue(r.code == 200 && type.startsWith("image/"))
        }
    }
}
