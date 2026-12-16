package app.yomu

import app.yomu.data.HentaiPawSource
import app.yomu.data.Net
import app.yomu.data.SearchSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Talks to hentaipaw.com to check the parser still matches it. Needs internet. Prints counts only, never titles. */
class LiveHentaiPawTest {

    @Test
    fun hentaipaw(): Unit = runBlocking {
        val s = HentaiPawSource()

        val p1 = s.list(SearchSpec(), null)
        println("hp newest: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "titled=${p1.items.count { it.title.isNotEmpty() }}, withLanguage=${p1.items.count { it.language.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.items.all { it.thumb.startsWith("https://") })
        assertTrue(p1.next != null)

        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        val overlap = p2.items.count { a -> p1.items.any { it.id == a.id } }
        println("hp page 2: ${p2.items.size} items, overlap=$overlap, next=${p2.next}")
        assertTrue(p2.items.isNotEmpty())
        // The site repeats a block of ten galleries between the first two pages (checked by hand), so only a partial overlap is expected.
        assertTrue(overlap < p2.items.size / 2)

        delay(1000)
        val search = s.list(SearchSpec(text = "english"), null)
        println("hp search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())

        delay(1000)
        val g = p1.items.first()
        val d = s.detail(g)
        println("hp detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, thumbs=${d.firstPages.count { it.thumb != null }}, " +
            "directRefs=${d.firstPages.count { it.ref.startsWith("https://") }}, titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        assertEquals(0, d.firstPages.first().index)
        assertTrue(s.pages(d.gallery, 1).isEmpty())

        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.last(), 0))

        delay(1000)
        val sug = s.suggest("a")
        println("hp suggest: ${sug.size} tags")
        assertTrue(sug.isNotEmpty())

        // A tag listing needs the tag's numeric id: one seen on the gallery page, or else one from the popular tags.
        val tag = d.tags.firstOrNull { it.ns == "tag" } ?: d.tags.firstOrNull() ?: sug.first()
        delay(1000)
        val tagged = s.list(SearchSpec(include = listOf(tag)), null)
        println("hp tag browse (${tag.ns}): ${tagged.items.size} items, next=${tagged.next}")
        assertTrue(tagged.items.isNotEmpty())

        delay(1000)
        val tagPopular = s.list(SearchSpec(include = listOf(tag), sort = "popular"), null)
        println("hp tag browse, popular: ${tagPopular.items.size} items, sameFirst=${tagPopular.items.firstOrNull()?.id == tagged.items.first().id}")
        assertTrue(tagPopular.items.isNotEmpty())

        delay(1000)
        val weekly = s.list(SearchSpec(sort = "weekly"), null)
        println("hp top this week: ${weekly.items.size} items, next=${weekly.next}")
        assertTrue(weekly.items.isNotEmpty())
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
