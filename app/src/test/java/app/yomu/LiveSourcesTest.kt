package app.yomu

import app.yomu.data.EHentaiSource
import app.yomu.data.MusesSource
import app.yomu.data.NHentaiSource
import app.yomu.data.Net
import app.yomu.data.SearchSpec
import app.yomu.data.Source
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Talks to the real sites to check the parsers still match them. Needs internet.
 * Prints counts only, never titles.
 */
class LiveSourcesTest {

    @Test
    fun ehentai() = runBlocking {
        val s = EHentaiSource()
        walk(s, SearchSpec(language = "english", categories = setOf("Doujinshi", "Manga"), minRating = 4, minPages = 10))
        val tagged = s.list(SearchSpec(include = listOf(Tag("other", "full color")), exclude = listOf(Tag("other", "ai generated"))), null)
        println("eh tag search: ${tagged.items.size} items, withTags=${tagged.items.count { it.tags.isNotEmpty() }}")
        assertTrue(tagged.items.isNotEmpty())
        for (sort in listOf("popular", "top15")) {
            delay(1500)
            val p = s.list(SearchSpec(sort = sort), null)
            println("eh sort=$sort: ${p.items.size} items, next=${p.next}")
            assertTrue(p.items.isNotEmpty())
        }
    }

    @Test
    fun nhentai() = runBlocking {
        val s = NHentaiSource()
        walk(s, SearchSpec(language = "english", sort = "popular-week", minPages = 10))
        val newest = s.list(SearchSpec(), null)
        println("nh newest: ${newest.items.size} items, next=${newest.next}")
        assertTrue(newest.items.isNotEmpty())
        val tagged = s.list(SearchSpec(include = listOf(Tag("tag", "full color")), exclude = listOf(Tag("female", "big breasts")), sort = "popular"), null)
        println("nh tag search: ${tagged.items.size} items")
        assertTrue(tagged.items.isNotEmpty())
    }

    @Test
    fun muses() = runBlocking {
        val s = MusesSource()
        val root = s.list(SearchSpec(), null)
        println("8m root: ${root.items.size} albums, next=${root.next}, thumbs=${root.items.count { it.thumb.startsWith("https://") }}")
        assertTrue(root.items.isNotEmpty())
        val folder = s.detail(root.items.first())
        println("8m first album: folder=${folder.isFolder}, children=${folder.children.size}, pages=${folder.pageCount}")
        val inside = s.list(SearchSpec(parent = root.items.first().id, sort = "date"), null)
        val inside2 = s.list(SearchSpec(parent = root.items.first().id, sort = "date"), inside.next)
        println("8m inside album: ${inside.items.size} then ${inside2.items.size}, next=${inside.next}")
        assertTrue(inside.items.isNotEmpty())
        val tag = s.list(SearchSpec(include = listOf(Tag("", "3d"))), null)
        println("8m tag: ${tag.items.size} albums, next=${tag.next}")
        assertTrue(tag.items.isNotEmpty())
        println("8m top: ${s.list(SearchSpec(sort = "top"), null).items.size} albums")
        println("8m suggest: ${s.suggest("b").size} tags")
        val search = s.list(SearchSpec(text = "english"), null)
        println("8m search: ${search.items.size} albums, next=${search.next}")
        // Walk down from a search hit until we reach an album that holds pictures.
        var g = search.items.maxByOrNull { it.id.count { c -> c == '/' } }!!
        var d = s.detail(g)
        var depth = 0
        while (d.isFolder && depth < 5) {
            g = d.children.first()
            d = s.detail(g)
            depth++
        }
        println("8m comic: pages=${d.pageCount}, thumbs=${d.firstPages.count { it.thumb != null }}, info=${d.info.map { it.first }}")
        assertTrue(d.pageCount > 0)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        checkImage(s.image(d.gallery, d.firstPages.last(), 1))
    }

    private suspend fun walk(s: Source, spec: SearchSpec) {
        val p1 = s.list(spec, null)
        println("${s.id} list: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "withPages=${p1.items.count { it.pages > 0 }}, withTags=${p1.items.count { it.tags.isNotEmpty() }}, rated=${p1.items.count { it.rating >= 0 }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.next != null)
        val p2 = s.list(spec, p1.next)
        println("${s.id} page 2: ${p2.items.size} items, overlap=${p2.items.count { a -> p1.items.any { it.id == a.id } }}")
        assertTrue(p2.items.isNotEmpty())

        val g = p1.items.first()
        val d = s.detail(g)
        println("${s.id} detail: pages=${d.pageCount}, chunk=${d.chunkSize}, first=${d.firstPages.size}, tags=${d.tags.size}, " +
            "namespaces=${d.tags.map { it.ns }.distinct()}, info=${d.info.map { it.first }}, sprite=${d.firstPages.firstOrNull()?.thumb?.isSprite}, " +
            "ratio=${d.firstPages.firstOrNull()?.ratio}, titled=${d.gallery.title.isNotEmpty()}, cover=${d.gallery.thumb.startsWith("https://")}")
        assertTrue(d.pageCount > 0)
        assertTrue(d.tags.isNotEmpty())
        assertEquals(0, d.firstPages.first().index)

        val lastChunk = (d.pageCount - 1) / d.chunkSize
        if (lastChunk > 0) {
            val last = s.pages(g, lastChunk)
            println("${s.id} last chunk $lastChunk: ${last.size} pages, last index=${last.lastOrNull()?.index}")
            assertEquals(d.pageCount - 1, last.last().index)
        }
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        checkImage(s.image(d.gallery, d.firstPages.first(), 1))

        val sug = s.suggest("full c")
        println("${s.id} suggest: ${sug.size} tags, e.g. ${sug.firstOrNull()?.label}")
        assertTrue(sug.isNotEmpty())
    }

    private fun checkImage(url: String) {
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            val bytes = r.body?.bytes()?.size ?: 0
            println("  image: ${r.code} $type $bytes bytes from ${r.request.url.host}")
            assertTrue(r.isSuccessful && type.startsWith("image/") && bytes > 5000)
        }
    }
}
