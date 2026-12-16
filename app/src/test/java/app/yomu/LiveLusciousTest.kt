package app.yomu

import app.yomu.data.LusciousSource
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
 * Talks to the real luscious.net to check the source still matches it. Needs internet.
 * Prints counts only, never titles.
 */
class LiveLusciousTest {

    @Test
    fun luscious(): Unit = runBlocking {
        val s = LusciousSource()

        val p1 = s.list(SearchSpec(), null)
        println("lu newest: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withPages=${p1.items.count { it.pages > 0 }}, withTags=${p1.items.count { it.tags.isNotEmpty() }}, withLanguage=${p1.items.count { it.language.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("lu page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "teacher"), null)
        println("lu search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "creampie")), exclude = listOf(Tag("tag", "anal"))), null)
        val wanted = tagged.items.count { g -> g.tags.any { it.name == "creampie" } }
        val unwanted = tagged.items.count { g -> g.tags.any { it.ns == "tag" && it.name == "anal" } }
        println("lu tag browse: ${tagged.items.size} items, withIncluded=$wanted, withExcluded=$unwanted")
        assertTrue(tagged.items.isNotEmpty())
        assertEquals(tagged.items.size, wanted)
        assertEquals(0, unwanted)

        delay(1000)
        val japanese = s.list(SearchSpec(language = "japanese", sort = "rating_all_time"), null)
        println("lu language + sort: ${japanese.items.size} items, japanese=${japanese.items.count { it.language == "japanese" }}")
        assertTrue(japanese.items.isNotEmpty())
        assertEquals(japanese.items.size, japanese.items.count { it.language == "japanese" })

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("lu detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, namespaces=${d.tags.map { it.ns }.distinct()}, " +
            "info=${d.info.map { it.first }}, thumbs=${d.firstPages.count { it.thumb != null }}, ratio=${d.firstPages.firstOrNull()?.ratio}, " +
            "titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}, web=${s.webUrl(d.gallery).startsWith("https://www.luscious.net/albums/")}")
        assertTrue(d.pageCount > 0)
        assertTrue(d.firstPages.isNotEmpty())
        assertEquals(0, d.firstPages.first().index)

        var lastPage = d.firstPages.last()
        val lastChunk = (d.pageCount - 1) / d.chunkSize
        if (lastChunk > 0) {
            delay(1000)
            val last = s.pages(g, lastChunk)
            println("lu last chunk $lastChunk: ${last.size} pages, last index=${last.lastOrNull()?.index}")
            assertTrue(last.isNotEmpty())
            assertEquals(d.pageCount - 1, last.last().index)
            lastPage = last.last()
        }

        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(d.gallery, lastPage, 0))
        delay(1000)
        checkImage(s.image(d.gallery, lastPage, 1))

        delay(1000)
        val sug = s.suggest("gens")
        println("lu suggest: ${sug.size} tags, namespaces=${sug.map { it.ns }.distinct()}")
        assertTrue(sug.isNotEmpty())
    }

    /** Asks for the image and looks at the answer's headers only; the body is not read. */
    private fun checkImage(url: String) {
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            println("  image: ${r.code} $type from ${r.request.url.host}")
            assertEquals(200, r.code)
            assertTrue(type.startsWith("image/"))
        }
    }
}
