package app.yomu

import app.yomu.data.GalleryCmsSource
import app.yomu.data.MangaDexSource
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

/** Live checks for the four sites that share one reader, and for MangaDex. Prints counts only, never titles. */
class LiveCmsTest {

    @Test
    fun hentaiFox() = runBlocking { walk(GalleryCmsSource.hentaiFox(), "big breasts") }

    @Test
    fun imHentai() = runBlocking {
        val s = GalleryCmsSource.imHentai()
        walk(s, "big breasts")
        delay(1000)
        val f = s.list(SearchSpec(language = "english", categories = setOf("Manga", "Doujinshi")), null)
        println("${s.id} filtered: ${f.items.size} items, english=${f.items.count { it.language == "english" }}, next=${f.next}")
        assertTrue(f.items.isNotEmpty())
        delay(1000)
        val pop = s.list(SearchSpec(sort = "popular"), null)
        println("${s.id} popular home: ${pop.items.size} items, next=${pop.next}")
        assertTrue(pop.items.isNotEmpty())
    }

    @Test
    fun asmHentai() = runBlocking { walk(GalleryCmsSource.asmHentai(), "big breasts") }

    @Test
    fun comicPorn() = runBlocking { walk(GalleryCmsSource.comicPorn(), "big breasts") }

    @Test
    fun mangaDex() = runBlocking {
        val s = MangaDexSource()
        val p1 = s.list(SearchSpec(language = "english"), null)
        println("md list: ${p1.items.size} items, next=${p1.next}, covers=${p1.items.count { it.thumb.startsWith("https://") }}, withTags=${p1.items.count { it.tags.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty() && p1.next != null)
        delay(500)
        val p2 = s.list(SearchSpec(language = "english"), p1.next)
        println("md page 2: ${p2.items.size} items, overlap=${p2.items.count { a -> p1.items.any { it.id == a.id } }}")
        delay(500)
        val adult = s.list(SearchSpec(categories = setOf("Erotica", "Pornographic"), sort = "followedCount", language = "english",
            include = listOf(Tag("genre", "romance")), exclude = listOf(Tag("theme", "monsters"))), null)
        println("md adult + tags: ${adult.items.size} items, ratings=${adult.items.map { it.category }.distinct()}")
        assertTrue(adult.items.isNotEmpty())
        delay(500)
        val search = s.list(SearchSpec(text = "love", sort = "relevance"), null)
        println("md search: ${search.items.size} items")
        assertTrue(search.items.isNotEmpty())
        println("md suggest: ${s.suggest("rom").map { it.label }}")
        delay(500)
        val d = s.detail(adult.items.first())
        println("md title: folder=${d.isFolder}, children=${d.children.size}, tags=${d.tags.size}, info=${d.info.map { it.first }}")
        assertTrue(d.isFolder)
        delay(500)
        val inside = s.list(SearchSpec(parent = d.gallery.id, parentTitle = d.gallery.title, language = "english"), null)
        println("md chapters: ${inside.items.size}, next=${inside.next}, languages=${inside.items.map { it.language }.distinct()}, withPages=${inside.items.count { it.pages > 0 }}")
        assertTrue(inside.items.isNotEmpty())
        delay(500)
        val ch = s.detail(inside.items.last())
        println("md chapter: pages=${ch.pageCount}, first=${ch.firstPages.size}")
        assertTrue(ch.pageCount > 0)
        checkImage(s.image(ch.gallery, ch.firstPages.first(), 0))
        delay(500)
        checkImage(s.image(ch.gallery, ch.firstPages.last(), 1))
    }

    private suspend fun walk(s: Source, tagName: String) {
        val p1 = s.list(SearchSpec(), null)
        println("${s.id} list: ${p1.items.size} items, next=${p1.next}, thumbs=${p1.items.count { it.thumb.startsWith("https://") }}, " +
            "titled=${p1.items.count { it.title.isNotEmpty() }}, withCategory=${p1.items.count { it.category.isNotEmpty() }}, withLanguage=${p1.items.count { it.language.isNotEmpty() }}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue(p1.next != null)
        assertEquals(p1.items.size, p1.items.count { it.thumb.startsWith("https://") })
        delay(1000)
        val p2 = s.list(SearchSpec(), p1.next)
        println("${s.id} page 2: ${p2.items.size} items, overlap=${p2.items.count { a -> p1.items.any { it.id == a.id } }}, next=${p2.next}")
        assertTrue(p2.items.isNotEmpty())
        // These sites cache each listing page separately, so a few galleries can repeat across the boundary
        // when new uploads land in between. The app drops repeats, so only a large overlap means a real bug.
        assertTrue(p2.items.count { a -> p1.items.any { it.id == a.id } } < 10)
        delay(1000)

        val tag =s.list(SearchSpec(include = listOf(Tag("tag", tagName))), null)
        println("${s.id} tag: ${tag.items.size} items, next=${tag.next}")
        assertTrue(tag.items.isNotEmpty() && tag.next != null)
        delay(1000)
        val tag2 = s.list(SearchSpec(include = listOf(Tag("tag", tagName))), tag.next)
        println("${s.id} tag page 2: ${tag2.items.size} items, overlap=${tag2.items.count { a -> tag.items.any { it.id == a.id } }}")
        assertTrue(tag2.items.isNotEmpty())
        delay(1000)
        if (s.sorts.size > 1) {
            val pop = s.list(SearchSpec(include = listOf(Tag("tag", tagName)), sort = "popular"), null)
            println("${s.id} tag popular: ${pop.items.size} items, sameAsNewest=${pop.items.map { it.id } == tag.items.map { it.id }}")
            assertTrue(pop.items.isNotEmpty())
            delay(1000)
        }
        val search = s.list(SearchSpec(text = "school"), null)
        println("${s.id} search: ${search.items.size} items, next=${search.next}")
        assertTrue(search.items.isNotEmpty())
        delay(1000)

        val d = s.detail(tag.items.first())
        println("${s.id} detail: pages=${d.pageCount}, first=${d.firstPages.size}, tags=${d.tags.size}, namespaces=${d.tags.map { it.ns }.distinct()}, " +
            "directLinks=${d.firstPages.count { it.ref.isNotEmpty() }}, ratio=${d.firstPages.firstOrNull()?.ratio}, titled=${d.gallery.title.isNotEmpty()}, info=${d.info.map { it.first }}")
        assertTrue(d.pageCount > 0)
        assertTrue(d.tags.any { it.ns == "tag" })
        checkImage(d.firstPages.first().thumb!!.url, 500)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages.last(), 0))
        delay(1000)
        checkImage(s.image(d.gallery, d.firstPages[d.pageCount / 2], 1))
        delay(1000)
        val sug = s.suggest("big")
        println("${s.id} suggest: ${sug.size} tags, hasBigBreasts=${sug.any { it.name == "big breasts" }}")
    }

    private fun checkImage(url: String, minBytes: Int = 5000) {
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            val bytes = r.body?.bytes()?.size ?: 0
            println("  image: ${r.code} $type $bytes bytes from ${r.request.url.host}")
            assertTrue(r.isSuccessful && type.startsWith("image/") && bytes > minBytes)
        }
    }
}
