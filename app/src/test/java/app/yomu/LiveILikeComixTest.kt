package app.yomu

import app.yomu.data.ILikeComixSource
import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Talks to ilikecomix.com (WordPress REST API). Needs internet. Prints counts only, never titles. */
class LiveILikeComixTest {

    @Test
    fun iLikeComix() = runBlocking {
        val s = ILikeComixSource()

        val p1 = s.list(SearchSpec(), null)
        val withThumb = p1.items.count { it.thumb.startsWith("https://") }
        println("ilc newest: ${p1.items.size} items, next=${p1.next}, thumbs=$withThumb, titled=${p1.items.count { it.title.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        // A post without a featured picture has no cover; every cover there is must be https.
        assertTrue(p1.items.all { it.thumb.isEmpty() || it.thumb.startsWith("https://") })
        assertTrue(withThumb * 2 >= p1.items.size)
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("ilc page 2: ${p2.items.size} items, overlap=$overlap")
        assertTrue(p2.items.isNotEmpty())
        assertEquals(0, overlap)

        delay(1000)
        val search = s.list(SearchSpec(text = "school", sort = "modified"), null)
        println("ilc search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("ilc detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "ratio=${d.firstPages.firstOrNull()?.ratio}, titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}, " +
            "web=${s.webUrl(d.gallery).startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)

        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.last(), 0))

        delay(1000)
        val sug = s.suggest("big")
        println("ilc suggest: ${sug.size} tags, namespaces=${sug.map { it.ns }.distinct()}")
        assertTrue(sug.isNotEmpty())

        // Browse by a tag of the comic itself, or by a suggested one when the comic has none.
        val tag = d.tags.firstOrNull { it.ns == "tag" } ?: sug.first()
        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(tag)), null)
        println("ilc tag browse (${tag.ns}): ${tagged.items.size} items, next=${tagged.next}")
        assertTrue(tagged.items.isNotEmpty())

        // A typed tag (found by name) with another one excluded.
        val typed = sug.first()
        val other = sug.firstOrNull { it != typed && it.ns == typed.ns }
        delay(1000)
        val filtered = s.list(SearchSpec(include = listOf(Tag(typed.ns, typed.name)), exclude = listOfNotNull(other)), null)
        println("ilc include + exclude: ${filtered.items.size} items, next=${filtered.next}, excluded=${other != null}")

        delay(1000)
        val nothing = s.list(SearchSpec(include = listOf(Tag("tag", "zz no such tag zz"))), null)
        println("ilc unknown tag: ${nothing.items.size} items")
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
