package app.yomu

import app.yomu.data.AlbumLink
import app.yomu.data.AlbumPath
import app.yomu.data.Gallery
import app.yomu.data.GalleryDetail
import app.yomu.data.ListPage
import app.yomu.data.PageRef
import app.yomu.data.SearchSpec
import app.yomu.data.SortOption
import app.yomu.data.Source
import app.yomu.data.Tag
import app.yomu.data.Thumb
import kotlinx.coroutines.delay
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** A made-up site with drawn placeholder pictures, for looking at the screens without any real content. */
class DemoSource(private val dir: File) : Source {
    override val id = "demo"
    override val name = "Demo"
    override val sorts = listOf(SortOption("new", "Newest"), SortOption("popular", "Popular"), SortOption("top", "Top this week", usesQuery = false))
    override val categories = listOf("Doujinshi", "Manga", "Artist CG", "Western")
    override val languages = listOf("english", "japanese", "spanish")
    override val supportsMinRating = true
    override val supportsPageRange = true
    private val pageCount = 36

    private fun picture(name: String, w: Int, h: Int, label: String, hue: Float): String {
        val file = File(dir, "$name.png")
        if (!file.exists()) {
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.paint = GradientPaint(0f, 0f, Color.getHSBColor(hue, 0.45f, 0.75f), w.toFloat(), h.toFloat(), Color.getHSBColor(hue + 0.12f, 0.55f, 0.35f))
            g.fillRect(0, 0, w, h)
            g.color = Color(255, 255, 255, 60)
            for (i in 1..9) g.drawLine(0, h * i / 10, w, h * i / 10)
            g.color = Color.WHITE
            g.font = Font("SansSerif", Font.BOLD, w / 4)
            val fm = g.fontMetrics
            g.drawString(label, (w - fm.stringWidth(label)) / 2, h / 2 + fm.ascent / 3)
            g.font = Font("SansSerif", Font.PLAIN, (w / 40).coerceAtLeast(9))
            for (i in 0 until 12) g.drawString("Small text to check how sharp a zoomed page is, line ${i + 1}.", w / 12, h * 2 / 3 + i * (w / 30))
            g.dispose()
            dir.mkdirs()
            ImageIO.write(img, "png", file)
        }
        return "file:///" + file.absolutePath.replace(File.separatorChar, '/')
    }

    private fun gallery(n: Int) = Gallery(
        sourceId = id, id = "g$n", title = "Sample gallery number $n with a title long enough to wrap onto a second line",
        thumb = picture("cover$n", 300, 420, "$n", (n * 37 % 100) / 100f),
        category = categories[n % categories.size], language = languages[n % languages.size], pages = pageCount,
        rating = 3f + (n % 20) / 10f, favorites = n * 13 % 900, posted = "2026-11-${"%02d".format(n % 28 + 1)}", uploader = "uploader${n % 5}",
        tags = listOf(Tag("artist", "sample artist"), Tag("female", "glasses"), Tag("male", "hat"), Tag("other", "full color"), Tag("language", "english")),
    )

    override suspend fun list(spec: SearchSpec, cursor: String?): ListPage {
        delay(150)
        val start = cursor?.toInt() ?: 0
        val total = if (spec.text == "nothing") 0 else if (spec.parent.isNotEmpty()) 9 else 120
        val items = (start until minOf(start + 30, total)).map { gallery(it + 1) }
        return ListPage(items, if (start + 30 < total) "${start + 30}" else null)
    }

    private fun pageRef(i: Int) = PageRef(i, "p$i", Thumb(picture("thumb$i", 180, 260, "${i + 1}", (i * 11 % 100) / 100f), w = 180, h = 260), 900f / 1300f)

    override suspend fun detail(g: Gallery): GalleryDetail {
        delay(150)
        if (g.id.startsWith("artist")) return GalleryDetail(g.copy(category = AlbumPath.ARTIST), children = listOf(gallery(1)))
        return GalleryDetail(
            gallery = g,
            altTitle = "サンプルギャラリー",
            tags = listOf(
                Tag("artist", "sample artist"), Tag("parody", "original"), Tag("female", "glasses"), Tag("female", "ponytail"), Tag("female", "long hair"),
                Tag("male", "hat"), Tag("other", "full color"), Tag("other", "story arc"), Tag("language", "english"), Tag("language", "translated"),
            ),
            pageCount = pageCount,
            chunkSize = 20,
            firstPages = (0 until 20).map { pageRef(it) },
            info = listOf("Posted" to g.posted, "Uploader" to g.uploader, "File size" to "48.2 MB"),
            links = listOf(
                AlbumLink(AlbumPath.ARTIST, Gallery(id, "artist1", title = "Sample Artist", category = AlbumPath.ARTIST)),
                AlbumLink(AlbumPath.SERIES, Gallery(id, "artist1/series", title = "Sample Series")),
            ),
        )
    }

    override suspend fun pages(g: Gallery, chunk: Int): List<PageRef> {
        delay(150)
        return (chunk * 20 until minOf(chunk * 20 + 20, pageCount)).map { pageRef(it) }
    }

    override suspend fun image(g: Gallery, page: PageRef, attempt: Int): String =
        picture("page${page.index}", 900, 1300, "${page.index + 1}", (page.index * 11 % 100) / 100f)

    override suspend fun suggest(text: String): List<Tag> = listOf(Tag("female", "$text one"), Tag("male", "$text two"), Tag("other", "$text three"))

    override fun webUrl(g: Gallery) = "https://example.com/${g.id}"
}
