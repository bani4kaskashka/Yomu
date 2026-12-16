package app.yomu

import app.yomu.data.Gallery
import app.yomu.data.MultpornSource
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
 * Talks to the real multporn.net to check the parser still matches it. Needs internet.
 * Prints counts only, never titles.
 */
class LiveMultpornTest {

    @Test
    fun multporn(): Unit = runBlocking {
        val s = MultpornSource()

        val p1 = s.list(SearchSpec(), null)
        println("mp newest: ${p1.items.size} items, next=${p1.next != null}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "kinds=${p1.items.map { it.category }.distinct()}, rated=${p1.items.count { it.rating >= 0 }}, withTags=${p1.items.count { it.tags.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("mp page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next != null}")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "elf"), null)
        println("mp search: ${search.items.size} items, next=${search.next != null}, kinds=${search.items.map { it.category }.distinct()}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "fantasy"))), null)
        println("mp tag: ${tagged.items.size} items, next=${tagged.next != null}")
        assertTrue(tagged.items.isNotEmpty())
        delay(1000)
        val tagged2 = s.list(SearchSpec(include = listOf(Tag("tag", "fantasy"))), tagged.next)
        println("mp tag page 2: ${tagged2.items.size} items, overlap=${tagged2.items.count { a -> tagged.items.any { it.id == a.id } }}")
        assertTrue(tagged2.items.isNotEmpty())

        delay(1000)
        val comics = s.list(SearchSpec(categories = setOf("Comics"), sort = "views"), null)
        println("mp most viewed comics: ${comics.items.size} items, comics=${comics.items.count { it.id.startsWith("comics/") }}")
        assertTrue(comics.items.isNotEmpty())

        delay(1000)
        val manga = s.list(SearchSpec(categories = setOf("Hentai manga"), language = "english"), null)
        println("mp newest manga: ${manga.items.size} items, manga=${manga.items.count { it.id.startsWith("hentai_manga/") }}")
        assertTrue(manga.items.isNotEmpty())

        // A section is a folder of galleries.
        delay(1000)
        val folder = s.detail(Gallery(sourceId = s.id, id = "comics/warcraft"))
        println("mp section: folder=${folder.isFolder}, children=${folder.children.size}")
        assertTrue(folder.isFolder)
        delay(1000)
        val inside = s.list(SearchSpec(parent = "comics/warcraft", sort = s.sorts.first().id), null)
        println("mp inside section: ${inside.items.size} items, next=${inside.next != null}")
        assertTrue(inside.items.isNotEmpty())

        delay(1000)
        // Prefer a gallery of a known kind; the mixed list can also carry things like GIF posts.
        var g = p1.items.firstOrNull { it.category.isNotEmpty() } ?: p1.items.first()
        var d = s.detail(g)
        if (d.isFolder) {
            delay(1000)
            g = s.list(SearchSpec(parent = g.id, sort = s.sorts.first().id), null).items.first()
            delay(1000)
            d = s.detail(g)
        }
        println("mp detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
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
        // The second choice is a resized copy.
        checkImage(s.image(d.gallery, d.firstPages.first(), 1))

        if (d.tags.isNotEmpty()) {
            delay(1000)
            // Printed only: the term pages of user uploads were not checked when this was written.
            for (ns in d.tags.map { it.ns }.distinct()) {
                delay(1000)
                val again = s.list(SearchSpec(include = listOf(d.tags.first { it.ns == ns })), null)
                println("mp browse a term of the gallery ($ns): ${again.items.size} items, next=${again.next != null}")
            }
        }

        delay(1000)
        val sug = s.suggest("an")
        println("mp suggest: ${sug.size} tags")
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
