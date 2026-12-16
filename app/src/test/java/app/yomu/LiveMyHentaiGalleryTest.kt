package app.yomu

import app.yomu.data.MyHentaiGallerySource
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
 * Talks to the real myhentaigallery.com to check the parser still matches it. Needs internet.
 * Prints counts only, never titles.
 */
class LiveMyHentaiGalleryTest {

    @Test
    fun myHentaiGallery(): Unit = runBlocking {
        val s = MyHentaiGallerySource()

        val p1 = s.list(SearchSpec(), null)
        println("mhg newest: ${p1.items.size} items, next=${p1.next != null}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withPages=${p1.items.count { it.pages > 0 }}, titled=${p1.items.count { it.title.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("mhg page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next != null}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "love"), null)
        println("mhg search: ${search.items.size} items, next=${search.next != null}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        // One request to look the tag up, one to list it.
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "monster"))), null)
        println("mhg tag: ${tagged.items.size} items, next=${tagged.next != null}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val sorted = s.list(SearchSpec(sort = "views"), null)
        println("mhg most viewed: ${sorted.items.size} items, next=${sorted.next != null}")
        assertTrue(sorted.items.isNotEmpty())

        delay(1000)
        val d = s.detail(p1.items.first())
        println("mhg detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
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
        delay(1000)
        // The fallback asks the reader page for the file.
        checkImage(s.image(d.gallery, d.firstPages.first(), 1))

        delay(1000)
        val sug = s.suggest("mons")
        println("mhg suggest: ${sug.size} tags")
        assertTrue(sug.isNotEmpty())

        if (d.tags.isNotEmpty()) {
            delay(1000)
            val again = s.list(SearchSpec(include = listOf(d.tags.first())), null)
            println("mhg browse a tag of the gallery (${d.tags.first().ns}): ${again.items.size} items")
            assertTrue(again.items.isNotEmpty())
        }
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
