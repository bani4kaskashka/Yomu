package app.yomu

import app.yomu.data.AlbumPath
import app.yomu.data.EHentaiSource
import app.yomu.data.ErofusSource
import app.yomu.data.GalleryDetail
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
        checkArtist(s, d)
    }

    /** A comic links to its artist's album, and that album lists the artist's work. */
    private suspend fun checkArtist(s: Source, d: GalleryDetail) {
        println("${s.id} links: ${d.links.map { it.role + " depth " + it.album.id.split('/').size }}")
        val artist = d.links.single { it.role == AlbumPath.ARTIST }.album
        assertTrue(artist.title.isNotBlank())
        assertTrue(d.gallery.id.startsWith(artist.id + "/"))
        delay(1000)
        val profile = s.detail(artist)
        println("${s.id} artist album: folder=${profile.isFolder}, children=${profile.children.size}, marked=${profile.gallery.category}, " +
            "cover=${profile.gallery.thumb.startsWith("https://")}, links=${profile.links.size}")
        assertTrue(profile.isFolder)
        assertEquals(AlbumPath.ARTIST, profile.gallery.category)
        assertTrue(profile.links.none { it.role == AlbumPath.ARTIST })
        delay(1000)
        val works = s.list(SearchSpec(parent = artist.id, sort = s.sorts.first().id), null)
        println("${s.id} artist works: ${works.items.size}, next=${works.next}")
        assertTrue(works.items.isNotEmpty())
        assertTrue(works.items.all { it.id.startsWith(artist.id + "/") })
    }

    @Test
    fun erofus() = runBlocking {
        val s = ErofusSource()
        val root = s.list(SearchSpec(), null)
        println("ero root: ${root.items.size} albums, next=${root.next}, thumbs=${root.items.count { it.thumb.startsWith("https://") }}, titled=${root.items.count { it.title.isNotBlank() }}")
        assertTrue(root.items.size > 20)
        assertTrue(root.next != null)
        delay(1000)
        val root2 = s.list(SearchSpec(), root.next)
        println("ero root page 2: ${root2.items.size} albums, overlap=${root2.items.count { a -> root.items.any { it.id == a.id } }}")
        assertTrue(root2.items.isNotEmpty())
        for (sort in listOf("liked", "viewed", "az")) {
            delay(1000)
            val p = s.list(SearchSpec(sort = sort), null)
            println("ero sort=$sort: ${p.items.size} albums, same first as newest=${p.items.first().id == root.items.first().id}")
            assertTrue(p.items.isNotEmpty())
        }
        delay(1000)
        val search = s.list(SearchSpec(text = "milf"), null)
        delay(1000)
        val narrowed = s.list(SearchSpec(text = "milf", include = listOf(Tag("", "incest"))), null)
        println("ero search: ${search.items.size} albums, next=${search.next}; with a tag: ${narrowed.items.size}, next=${narrowed.next}; " +
            "depths=${search.items.groupingBy { it.id.split('/').size }.eachCount()}, withArtist=${search.items.count { it.category.isNotEmpty() }}")
        assertTrue(search.items.isNotEmpty() && narrowed.items.isNotEmpty())
        delay(1000)
        val none = s.list(SearchSpec(text = "zzqxv"), null)
        println("ero search with no matches: ${none.items.size} albums")
        assertEquals(0, none.items.size)
        delay(1000)
        val tag = s.list(SearchSpec(include = listOf(Tag("", "big dick"))), null)
        println("ero tag: ${tag.items.size} albums, next=${tag.next}")
        assertTrue(tag.items.isNotEmpty())
        println("ero suggest: ${s.suggest("b").size} tags")

        // Walk down from a deep search hit until we reach an album that holds pictures.
        var g = search.items.maxByOrNull { it.id.count { c -> c == '/' } }!!
        var d = s.detail(g)
        var depth = 0
        while (d.isFolder && depth < 5) {
            delay(1000)
            g = d.children.first()
            d = s.detail(g)
            depth++
        }
        println("ero comic: pages=${d.pageCount}, thumbs=${d.firstPages.count { it.thumb != null }}, tags=${d.tags.size}, info=${d.info.map { it.first }}, " +
            "titled=${d.gallery.title.isNotBlank()}, cover=${d.gallery.thumb.startsWith("https://")}, ratio=${d.firstPages.firstOrNull()?.thumb?.ratio}")
        assertTrue(d.pageCount > 0)
        assertEquals(d.pageCount, d.firstPages.size)
        checkImage(s.image(d.gallery, d.firstPages.first(), 0))
        checkImage(s.image(d.gallery, d.firstPages.last(), 0))
        checkArtist(s, d)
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
