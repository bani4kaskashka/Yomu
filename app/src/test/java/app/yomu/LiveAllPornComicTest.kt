package app.yomu

import app.yomu.data.AllPornComicSource
import app.yomu.data.GalleryDetail
import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Talks to allporncomic.com. Needs internet. Prints counts only, never titles. */
class LiveAllPornComicTest {

    @Test
    fun allPornComic() = runBlocking {
        val s = AllPornComicSource()

        val p1 = s.list(SearchSpec(), null)
        println("apc newest: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "rated=${p1.items.count { it.rating >= 0 }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("apc page 2: ${p2.items.size} items, overlap=$overlap")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "school"), null)
        println("apc search: ${search.items.size} items, next=${search.next}, thumbs=${search.items.count { it.thumb.startsWith("https://") }}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        // A genre: its slug comes from the site's genre index.
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "big breasts")), sort = "views"), null)
        println("apc tag browse: ${tagged.items.size} items, next=${tagged.next}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val first = open(s, s.detail(p1.items.first()), "newest")
        assertTrue(first.pageCount > 0)
        assertEquals(first.pageCount, first.firstPages.size)
        assertEquals(0, first.firstPages.first().index)
        delay(1000)
        checkImage(s.image(first.gallery, first.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(first.gallery, first.firstPages.last(), 0))

        // Search hits are often longer series, which exercises the folder of chapters.
        delay(1000)
        val second = open(s, s.detail(search.items.first()), "search hit")
        assertTrue(second.pageCount > 0)

        delay(1000)
        val sug = s.suggest("big")
        println("apc suggest: ${sug.size} tags, namespaces=${sug.map { it.ns }.distinct()}")
        assertTrue(sug.isNotEmpty())
    }

    /** Returns something readable: the comic itself, or its first chapter when the comic is a folder of chapters. */
    private suspend fun open(s: AllPornComicSource, d: GalleryDetail, what: String): GalleryDetail {
        println("apc $what detail: folder=${d.isFolder}, children=${d.children.size}, pages=${d.pageCount}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, titled=${d.gallery.title.isNotEmpty()}, " +
            "cover=${d.gallery.thumb.startsWith("https://")}")
        if (!d.isFolder) return d
        delay(1000)
        val inside = s.list(SearchSpec(parent = d.gallery.id, parentTitle = d.gallery.title, sort = s.sorts.first().id), null)
        println("apc $what chapters: ${inside.items.size}, next=${inside.next}, withPages=${inside.items.count { it.pages > 0 }}, " +
            "chapterIds=${inside.items.count { it.id.contains('/') }}")
        assertTrue(inside.items.isNotEmpty())
        assertEquals(d.children.size, inside.items.size)
        delay(1000)
        val chapter = s.detail(inside.items.first())
        println("apc $what first chapter: pages=${chapter.pageCount}, first=${chapter.firstPages.size}, folder=${chapter.isFolder}")
        return chapter
    }

    private fun checkImage(url: String) {
        assertTrue(url.startsWith("https://"))
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            println("  image: ${r.code} $type from ${r.request.url.host}")
            assertTrue(r.isSuccessful && type.startsWith("image/"))
        }
    }
}
