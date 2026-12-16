package app.yomu

import app.yomu.data.DoujinSexySource
import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Talks to doujin.sexy to check the parser still matches it. Needs internet. Prints counts only, never titles. */
class LiveDoujinSexyTest {

    @Test
    fun doujinSexy(): Unit = runBlocking {
        val s = DoujinSexySource()

        val p1 = s.list(SearchSpec(), null)
        println("ds newest: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "titled=${p1.items.count { it.title.isNotEmpty() }}, withPages=${p1.items.count { it.pages > 0 }}, withLanguage=${p1.items.count { it.language.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("ds page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "english"), null)
        println("ds search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "sole female")), sort = "popular"), null)
        println("ds tag browse, popular: ${tagged.items.size} items, next=${tagged.next}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val english = s.list(SearchSpec(language = "english"), null)
        println("ds language listing: ${english.items.size} items, english=${english.items.count { it.language == "english" }}, next=${english.next}")
        assertTrue(english.items.isNotEmpty())

        // Prefer a gallery longer than the thumbnail strip, so the last page has to come from its reader page.
        val g = p1.items.firstOrNull { it.pages > 12 } ?: p1.items.first()
        delay(1000)
        val d = s.detail(g)
        println("ds detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "directRefs=${d.firstPages.count { it.ref.startsWith("https://") }}, titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)
        assertTrue(s.pages(d.gallery, 1).isEmpty())

        val first = s.image(d.gallery, d.firstPages.first(), 0)
        delay(1000)
        checkImage(first)
        delay(1000)
        // attempt 1 reads the reader page instead of deriving the URL from the thumbnail; both should agree.
        val firstFromReader = s.image(d.gallery, d.firstPages.first(), 1)
        println("ds first page: derived URL equals reader page URL = ${first == firstFromReader}")
        delay(1000)
        val last = s.image(d.gallery, d.firstPages.last(), 0)
        delay(1000)
        checkImage(last)

        delay(1000)
        val sug = s.suggest("a")
        println("ds suggest: ${sug.size} tags")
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
