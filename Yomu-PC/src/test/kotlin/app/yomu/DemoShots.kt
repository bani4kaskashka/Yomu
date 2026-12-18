package app.yomu

import androidx.compose.ui.input.key.Key
import app.yomu.data.Store
import app.yomu.data.Tag
import app.yomu.ui.AppState
import app.yomu.ui.Entry
import app.yomu.ui.SourceGroup
import app.yomu.ui.allSourceGroups
import app.yomu.ui.newImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.system.exitProcess

/**
 * Draws every screen with a made-up site and saves pictures of them, to check the layout.
 * Run: gradlew demoShots -Pout=some/folder
 */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "build/shots")
    val tmp = Files.createTempDirectory("yomu-demo").toFile()
    val code = runBlocking(Dispatchers.Main) {
        val demo = DemoSource(File(tmp, "pictures"))
        val store = Store(File(tmp, "data"))
        store.defaultSource = "demo"
        val groups = listOf(SourceGroup("Made up", listOf(demo))) + allSourceGroups()
        val vm = AppState(store, groups, newImageLoader(File(tmp, "cache")))
        val stage = Stage(vm)
        var n = 0
        fun shot(name: String) = stage.shot(File(out, "%02d-%s.png".format(++n, name)))

        stage.settle(500)
        shot("age-gate")
        stage.click(640, 478)
        check(store.ageConfirmed) { "The 18+ button was not where the click went." }
        stage.await { vm.home.items.size >= 30 }
        stage.settle(1500)
        shot("browse-grid")
        store.listLayout = true
        stage.settle(1500)
        shot("browse-list")
        store.listLayout = false

        vm.home.update(vm.home.spec.copy(text = "sample", include = listOf(Tag("female", "glasses")), exclude = listOf(Tag("male", "hat"))))
        stage.await { vm.home.items.size >= 30 }
        stage.settle(800)
        shot("browse-search-tags")
        vm.home.update(vm.defaultSpec(demo))
        stage.await { vm.home.items.size >= 30 }

        vm.openGallery(vm.home.items[2])
        stage.await { (vm.stack.lastOrNull() as? Entry.Detail)?.model?.detail != null }
        stage.settle(1500)
        shot("gallery")
        val detail = (vm.stack.last() as Entry.Detail).model
        store.toggleFavorite(detail.gallery)

        vm.openReader(detail, 0)
        check(stage.await { (vm.stack.lastOrNull() as? Entry.Reader)?.model?.shown?.isNotEmpty() == true }) { "No page was drawn." }
        stage.settle(1200)
        shot("reader-scroll")
        val reader = (vm.stack.last() as Entry.Reader).model
        stage.key(Key.DirectionRight)
        stage.key(Key.DirectionRight)
        stage.key(Key.DirectionRight)
        println("scroll mode, after three presses of Right: page ${reader.current + 1}")
        stage.click(640, 430)
        stage.settle(600)
        shot("reader-scroll-overlay")
        stage.click(640, 430)

        store.readerMode = "ltr"
        stage.settle(1200)
        shot("reader-page")
        stage.key(Key.DirectionRight)
        stage.key(Key.Spacebar)
        println("page mode, after Right and Space: page ${reader.current + 1}")
        stage.click(1200, 430)
        println("page mode, after a click on the right side: page ${reader.current + 1}")
        stage.wheel(640, 430, 1f)
        println("page mode, after one turn of the wheel: page ${reader.current + 1}")
        stage.key(Key.Equals)
        stage.key(Key.Equals)
        stage.settle(600)
        shot("reader-page-zoomed")
        stage.key(Key.Zero)
        store.readerMode = "rtl"
        stage.settle(600)
        val before = reader.current
        stage.key(Key.DirectionLeft)
        println("right to left, Left goes forward: ${reader.current == before + 1}")
        stage.key(Key.G)
        stage.settle(600)
        shot("reader-page-overlay")
        stage.key(Key.Escape)
        println("after Esc the reader is closed: ${vm.stack.lastOrNull() is Entry.Detail}, history remembers page ${store.historyFor(detail.gallery)?.page?.plus(1)}")
        stage.settle(800)
        shot("gallery-continue")
        store.readerMode = "vertical"

        vm.goHome(1)
        stage.settle(1200)
        shot("library-favourites")
        vm.goHome(2)
        stage.settle(800)
        shot("settings")
        vm.goHome(0)
        stage.settle(500)
        stage.close()
        vm.shutdown()
        0
    }
    tmp.deleteRecursively()
    println("Pictures are in ${out.absolutePath}")
    exitProcess(code)
}
