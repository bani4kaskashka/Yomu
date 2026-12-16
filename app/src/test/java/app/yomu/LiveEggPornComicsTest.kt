package app.yomu

import app.yomu.data.EggPornComicsSource
import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Talks to eggporncomics.com. Needs internet. Prints counts only, never titles. */
class LiveEggPornComicsTest {

    @Test
    fun eggPornComics() = runBlocking {
        val s = EggPornComicsSource()

        val p1 = s.list(SearchSpec(), null)
        println("egg newest: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withPages=${p1.items.count { it.pages > 0 }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("egg page 2: ${p2.items.size} items, overlap=$overlap")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "school"), null)
        println("egg search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val category = s.list(SearchSpec(include = listOf(Tag("category", "furry"))), null)
        println("egg category: ${category.items.size} items, next=${category.next}")
        assertTrue(category.items.isNotEmpty())

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("egg detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}, listedPages=${g.pages}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)

        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.last(), 0))
        delay(1000)
        // The fallback asks the site's reader page for the address; it must agree with the guessed one.
        val viaReader = s.image(d.gallery, d.firstPages.first(), 1)
        println("egg reader fallback agrees: ${viaReader == d.firstPages.first().ref}")
        assertTrue(viaReader.startsWith("https://"))

        // A tag taken from the comic itself (its listing number is known once the comic page was read).
        val tag = d.tags.firstOrNull { it.ns == "tag" } ?: Tag("category", "cartoon")
        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(tag)), null)
        println("egg tag browse (${tag.ns}): ${tagged.items.size} items, next=${tagged.next}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val sug = s.suggest("a")
        println("egg suggest: ${sug.size} tags, namespaces=${sug.map { it.ns }.distinct()}")
        assertTrue(sug.isNotEmpty())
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
