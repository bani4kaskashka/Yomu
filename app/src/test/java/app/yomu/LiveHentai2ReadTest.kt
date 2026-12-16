package app.yomu

import app.yomu.data.GalleryDetail
import app.yomu.data.Hentai2ReadSource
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
 * Talks to the real hentai2read.com to check the source still matches it. Needs internet.
 * Prints counts only, never titles.
 */
class LiveHentai2ReadTest {

    @Test
    fun hentai2read(): Unit = runBlocking {
        val s = Hentai2ReadSource()

        val p1 = s.list(SearchSpec(), null)
        println("h2r latest: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withPages=${p1.items.count { it.pages > 0 }}, rated=${p1.items.count { it.rating >= 0 }}, categories=${p1.items.map { it.category }.distinct()}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("h2r page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "teacher"), null)
        println("h2r search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "glasses")), sort = "newest", categories = setOf("Doujinshi")), null)
        println("h2r tag browse: ${tagged.items.size} items, doujinshi=${tagged.items.count { it.id.startsWith("doujinshi/") }}, next=${tagged.next}")
        assertTrue(tagged.items.isNotEmpty())
        assertEquals(tagged.items.size, tagged.items.count { it.id.startsWith("doujinshi/") })

        // The first result, whatever it is: a single chapter opens directly, a longer series is a folder.
        delay(1000)
        val first = open(s, s.detail(p1.items.first()))
        assertTrue(first.pageCount > 0)

        // A series that certainly has several chapters, to walk the folder path.
        delay(1000)
        val longest = s.list(SearchSpec(sort = "most-chapters"), null)
        assertTrue(longest.items.isNotEmpty())
        delay(1000)
        val series = s.detail(longest.items.first())
        println("h2r series: folder=${series.isFolder}, children=${series.children.size}, tags=${series.tags.size}, namespaces=${series.tags.map { it.ns }.distinct()}, " +
            "info=${series.info.map { it.first }}, titled=${series.gallery.title.isNotEmpty()}")
        assertTrue(series.isFolder)
        assertTrue(series.tags.isNotEmpty())
        delay(1000)
        val chapter = open(s, series)
        assertTrue(chapter.pageCount > 0)

        // Browse by a namespaced tag the series page taught us (artist, parody ...), if it has one.
        val named = series.tags.firstOrNull { it.ns != "tag" }
        if (named != null) {
            delay(1000)
            val byName = s.list(SearchSpec(include = listOf(named)), null)
            println("h2r browse by ${named.ns}: ${byName.items.size} items")
            assertTrue(byName.items.isNotEmpty())
        }

        delay(1000)
        val sug = s.suggest("gla")
        println("h2r suggest: ${sug.size} tags")
        assertTrue(sug.isNotEmpty())
    }

    /** Opens [d] for reading: lists inside it first when it is a folder. Checks the first and last image. */
    private suspend fun open(s: Hentai2ReadSource, d: GalleryDetail): GalleryDetail {
        var reading = d
        if (d.isFolder) {
            val inside = s.list(SearchSpec(parent = d.gallery.id, sort = s.sorts.first().id), null)
            println("h2r inside folder: ${inside.items.size} chapters, next=${inside.next}")
            assertTrue(inside.items.isNotEmpty())
            delay(1000)
            reading = s.detail(inside.items.first())
        }
        println("h2r reading: pages=${reading.pageCount}, chunk=${reading.chunkSize}, first=${reading.firstPages.size}, thumbs=${reading.firstPages.count { it.thumb != null }}, " +
            "ratio=${reading.firstPages.firstOrNull()?.ratio}, info=${reading.info.map { it.first }}, web=${s.webUrl(reading.gallery).startsWith("https://hentai2read.com/")}")
        assertTrue(reading.pageCount > 0)
        assertEquals(reading.pageCount, reading.firstPages.size)
        assertEquals(0, reading.firstPages.first().index)
        assertTrue(s.pages(reading.gallery, 1).isEmpty())
        delay(1000)
        checkImage(s.image(reading.gallery, reading.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(reading.gallery, reading.firstPages.last(), 0))
        reading.firstPages.first().thumb?.let {
            delay(1000)
            checkImage(it.url)
        }
        return reading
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
