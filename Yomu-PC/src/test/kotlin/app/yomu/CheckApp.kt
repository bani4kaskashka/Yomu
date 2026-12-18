package app.yomu

import androidx.compose.ui.input.key.Key
import app.yomu.data.Store
import app.yomu.ui.AppState
import app.yomu.ui.DetailModel
import app.yomu.ui.Entry
import app.yomu.ui.ReaderModel
import app.yomu.ui.newImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.system.exitProcess

/**
 * Walks through the whole app against a real site, off screen: the 18+ question, a listing, a search,
 * a gallery, the reader in both modes, favourites and history, and a restart. Needs internet.
 * Prints counts and numbers only, never titles, and saves no pictures.
 * Run: gradlew checkApp            (E-Hentai)
 *      gradlew checkApp -Psite=nh  (another site, by id)
 */
fun main(args: Array<String>) {
    val site = args.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "eh"
    val words = args.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "love"
    val tmp = Files.createTempDirectory("yomu-check").toFile()
    var failed = 0
    fun say(what: String, ok: Boolean, detail: String = "") {
        if (!ok) failed++
        println("${if (ok) "ok    " else "FAILED"}  $what${if (detail.isEmpty()) "" else "  ($detail)"}")
    }
    fun cacheSize() = File(tmp, "cache").walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1024

    runBlocking(Dispatchers.Main) {
        // First start.
        var store = Store(File(tmp, "data"))
        store.defaultSource = site
        var vm = AppState(store, imageLoader = newImageLoader(File(tmp, "cache")))
        var stage = Stage(vm)
        println("Site: ${vm.home.source.name}")
        stage.settle(500)
        say("first start asks the 18+ question and loads nothing before the answer", !store.ageConfirmed && !vm.home.started)
        val blank = stage.stats(90, 80, 1260, 850)
        stage.click(640, 478)
        say("the 18+ button lets you in", store.ageConfirmed)

        say("a listing loads", stage.await { vm.home.items.isNotEmpty() || vm.home.error != null } && vm.home.items.isNotEmpty(), "${vm.home.items.size} galleries, error=${vm.home.error}")
        stage.settle(5000)
        val grid = stage.stats(90, 80, 1260, 850)
        say("covers are drawn in the grid", grid.colours > blank.colours + 150, "empty screen: $blank; with covers: $grid")
        val before = vm.home.items.size
        stage.wheel(640, 500, 400f)
        stage.await(20) { vm.home.items.size > before || vm.home.ended }
        say("scrolling down loads more", vm.home.items.size > before || vm.home.ended, "$before, then ${vm.home.items.size}")
        delay(1000)

        stage.click(1181, 40)
        say("the List and Grid switch works", store.listLayout)
        stage.click(1181, 40)

        // Full screen: the button at the bottom of the side bar, F11, Alt+Enter, and Esc to leave.
        stage.click(40, 816)
        say("the Full screen button in the side bar works", vm.fullscreen)
        stage.click(40, 816)
        say("the same button leaves full screen", !vm.fullscreen)
        stage.key(Key.F11)
        say("F11 goes to full screen", vm.fullscreen)
        stage.key(Key.F11)
        say("F11 again leaves it", !vm.fullscreen)
        stage.key(Key.Enter, alt = true)
        say("Alt+Enter goes to full screen", vm.fullscreen)
        stage.key(Key.Escape)
        say("Esc leaves full screen and stays on the same screen", !vm.fullscreen && vm.stack.isEmpty() && vm.tab == 0)

        vm.home.update(vm.home.spec.copy(text = words))
        say("a search works", stage.await { !vm.home.loading } && vm.home.error == null, "${vm.home.items.size} results for a common word")
        delay(1000)
        vm.home.update(vm.home.spec.copy(text = ""))
        stage.await { vm.home.items.isNotEmpty() || vm.home.error != null }
        stage.settle(1500)

        // Open the first gallery with a click. Albums that only hold albums open as a listing: go one deeper.
        stage.click(188, 215)
        var hops = 0
        var detail: DetailModel? = null
        while (hops++ < 6) {
            stage.await { val top = vm.stack.lastOrNull(); (top is Entry.Detail && (top.model.detail != null || top.model.error != null)) || top is Entry.Browse }
            val top = vm.stack.lastOrNull()
            if (top is Entry.Detail) {
                detail = top.model
                break
            }
            if (top is Entry.Browse) {
                stage.await { top.model.items.isNotEmpty() || top.model.error != null }
                println("        an album of albums opened as a listing: ${top.model.items.size} inside, heart shown: ${top.model.album != null}")
                delay(1000)
                stage.click(188, 215)
            }
        }
        val d = detail?.detail
        say("a click on a gallery opens its page", d != null, "pages=${d?.pageCount}, tags=${d?.tags?.size}, details=${d?.info?.size}, thumbnails=${d?.firstPages?.count { it.thumb != null }}, links=${d?.links?.map { it.role }}, error=${detail?.error}")
        if (detail == null || d == null) return@runBlocking
        stage.settle(3000)

        stage.click(1243, 33)
        say("the heart saves the gallery", store.isFavorite(detail.gallery), "${store.favorites.size} favourite")
        stage.click(1195, 33)
        say("the Full screen button on the gallery page works", vm.fullscreen)
        stage.key(Key.Enter, alt = true)
        say("Alt+Enter leaves full screen and does not start reading", !vm.fullscreen && vm.stack.lastOrNull() is Entry.Detail)

        // A tag that many galleries share, when there is one: a brand new artist tag can still be empty in a site's search.
        (d.tags.firstOrNull { it.ns in setOf("female", "male", "other", "tag", "") } ?: d.tags.firstOrNull())?.let { tag ->
            delay(1000)
            vm.openTag(detail.source.id, tag)
            val browse = (vm.stack.last() as Entry.Browse).model
            say("a tag opens a listing for that tag", stage.await { !browse.loading } && browse.error == null, "${browse.items.size} galleries for a tag of the kind '${tag.ns}', error=${browse.error}")
            stage.key(Key.Escape)
            say("Esc goes back to the gallery", (vm.stack.lastOrNull() as? Entry.Detail)?.model === detail)
        }
        delay(1000)

        // The reader, scroll mode first. This is what the Read button does.
        vm.openReader(detail, 0)
        val reader = (vm.stack.lastOrNull() as? Entry.Reader)?.model
        say("Read opens the reader", reader != null)
        if (reader == null) return@runBlocking
        suspend fun drawn(page: Int = reader.current) = stage.await(60) { page in reader.shown }
        say("the first page is drawn", drawn(), "width to height ${reader.ratios[0]}, screen: ${stage.stats(200, 0, 1080, 860)}, state=${reader.states[0]?.javaClass?.simpleName}")
        say("history starts at page 1", store.historyFor(detail.gallery)?.page == 0)
        if (reader.count >= 8) {
            repeat(3) { stage.key(Key.DirectionRight) }
            say("Right three times goes to page 4", reader.current == 3, "now on page ${reader.current + 1}")
            say("page 4 is drawn", drawn())
            stage.key(Key.DirectionLeft)
            say("Left goes one page back", reader.current == 2, "now on page ${reader.current + 1}")
            val a = reader.current
            stage.key(Key.PageDown)
            stage.settle(600)
            println("        Page Down scrolls by a screen: page ${a + 1} -> ${reader.current + 1}")

            // Switch to page mode with the button in the bars.
            stage.click(640, 430)
            stage.click(771, 29)
            say("the direction buttons switch to pages, left to right", store.readerMode == "ltr")
            stage.click(1247, 29)
            say("the Full screen button in the reader works", vm.fullscreen)
            stage.key(Key.F11)
            say("F11 in the reader leaves full screen and keeps the reader open", !vm.fullscreen && vm.stack.lastOrNull() is Entry.Reader)
            stage.click(640, 430)
            stage.settle(500)
            val p = reader.current
            say("page mode shows the same page", drawn(), "page ${p + 1}, screen: ${stage.stats(200, 0, 1080, 860)}")
            stage.key(Key.DirectionRight)
            say("Right turns the page", reader.current == p + 1 && drawn())
            stage.key(Key.Spacebar)
            say("Space turns the page", reader.current == p + 2 && drawn())
            stage.click(100, 430)
            say("a click on the left side goes back", reader.current == p + 1)
            stage.wheel(640, 430, 1f)
            say("the mouse wheel turns the page", reader.current == p + 2)
            val normal = stage.stats(200, 0, 1080, 860)
            stage.key(Key.Equals)
            stage.key(Key.Equals)
            val zoomed = stage.stats(200, 0, 1080, 860)
            say("+ zooms in", normal != zoomed, "before: $normal; after: $zoomed")
            stage.key(Key.Zero)
            store.readerMode = "rtl"
            stage.settle(500)
            val r = reader.current
            stage.key(Key.DirectionLeft)
            say("right to left: Left goes forward", reader.current == r + 1)
            stage.key(Key.MoveEnd)
            say("End jumps to the last page", reader.current == reader.count - 1 && drawn(), "page ${reader.current + 1} of ${reader.count}")
            reader.jump(5)
            stage.settle(600)
            say("jumping to page 6 works", reader.current == 5 && drawn())
        }
        val stopped = reader.current
        stage.key(Key.Escape)
        say("Esc closes the reader", vm.stack.lastOrNull() is Entry.Detail)
        say("history remembers the page", store.historyFor(detail.gallery)?.page == stopped, "page ${stopped + 1}")
        val cached = cacheSize()
        say("pictures went into the temporary cache", cached > 50, "$cached KB")

        // Close the app and start it again.
        val key = detail.gallery.key
        val mode = store.readerMode
        stage.close()
        vm.shutdown()
        store = Store(File(tmp, "data"))
        say("after a restart the favourite is still there", store.favorites.size == 1 && store.favorites[0].key == key)
        say("after a restart the history is still there", store.history.size == 1 && store.history[0].page == stopped)
        say("after a restart the settings are still there", store.ageConfirmed && store.readerMode == mode && store.defaultSource == site, "reading direction $mode")
        vm = AppState(store, imageLoader = newImageLoader(File(tmp, "cache")))
        stage = Stage(vm)
        say("the second start goes straight to the listing", stage.await { vm.home.items.isNotEmpty() || vm.home.error != null } && vm.home.items.isNotEmpty(), "${vm.home.items.size} galleries")
        stage.click(40, 100)
        say("the Library button opens the library", vm.tab == 1)
        stage.settle(1500)
        stage.click(300, 150)
        val again = (vm.stack.lastOrNull() as? Entry.Detail)?.model
        say("a click on the favourite opens it", again != null && again.gallery.key == key)
        if (again != null) {
            stage.await { again.detail != null || again.error != null }
            val resume = store.historyFor(again.gallery)?.page ?: 0
            vm.openReader(again, resume)
            val second: ReaderModel? = (vm.stack.lastOrNull() as? Entry.Reader)?.model
            say("reading continues on the page you stopped on", second != null && second.current == stopped && stage.await(60) { stopped in second.shown }, "page ${second?.current?.plus(1)}")
            stage.key(Key.Escape)
            stage.key(Key.Escape)
        }
        stage.click(40, 160)
        say("the Settings button opens the settings", vm.tab == 2)
        stage.settle(500)
        vm.clearImageCache()
        stage.settle(500)
        say("clearing the image cache empties it", cacheSize() < cached / 4, "$cached KB before, ${cacheSize()} KB after")
        stage.close()
        vm.shutdown()
    }
    tmp.deleteRecursively()
    println(if (failed == 0) "Everything passed." else "$failed checks failed.")
    exitProcess(if (failed == 0) 0 else 1)
}
