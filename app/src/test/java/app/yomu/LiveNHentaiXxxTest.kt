package app.yomu

import app.yomu.data.NHentaiXxxSource
import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Talks to nhentai.xxx to check the parser still matches it. Needs internet. Prints counts only, never titles. */
class LiveNHentaiXxxTest {

    @Test
    fun nhentaiXxx(): Unit = runBlocking {
        val s = NHentaiXxxSource()

        val p1 = s.list(SearchSpec(), null)
        println("nx newest: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "titled=${p1.items.count { it.title.isNotEmpty() }}, withLanguage=${p1.items.count { it.language.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("nx page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next}")
        assertTrue(p2.items.isNotEmpty())
        // The site repeats the last gallery of one page at the top of the next (checked by hand), so one shared id is expected.
        assertTrue(overlap <= 1)

        delay(1000)
        val popularNow = s.list(SearchSpec(sort = "popular"), null)
        println("nx popular now: ${popularNow.items.size} items, next=${popularNow.next}")

        delay(1000)
        val search = s.list(SearchSpec(text = "english"), null)
        println("nx search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "glasses")), sort = "popular"), null)
        println("nx tag browse, popular: ${tagged.items.size} items, next=${tagged.next}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val japanese = s.list(SearchSpec(language = "japanese"), null)
        println("nx language listing: ${japanese.items.size} items, japanese=${japanese.items.count { it.language == "japanese" }}, next=${japanese.next}")
        assertTrue(japanese.items.isNotEmpty())

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("nx detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "ratio=${d.firstPages.firstOrNull()?.ratio}, extensions=${d.firstPages.map { it.ref.substringAfterLast('.') }.distinct()}, " +
            "titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)
        assertTrue(s.pages(d.gallery, 1).isEmpty())

        val first = s.image(d.gallery, d.firstPages.first(), 0)
        delay(1000)
        checkImage(first)
        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.last(), 0))
        delay(1000)
        checkImage(d.firstPages.last().thumb!!.url)
        delay(1000)
        // attempt 1 reads the reader page instead of building the URL; both should agree.
        println("nx first page: built URL equals reader page URL = ${first == s.image(d.gallery, d.firstPages.first(), 1)}")

        delay(1000)
        val sug = s.suggest("gl")
        println("nx suggest: ${sug.size} tags, first=${sug.firstOrNull()?.label}")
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
