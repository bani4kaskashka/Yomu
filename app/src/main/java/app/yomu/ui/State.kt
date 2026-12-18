package app.yomu.ui

import android.app.Application
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import app.yomu.data.AllPornComicSource
import app.yomu.data.DoujinSexySource
import app.yomu.data.DoujinsSource
import app.yomu.data.EHentaiSource
import app.yomu.data.EggPornComicsSource
import app.yomu.data.ErofusSource
import app.yomu.data.Gallery
import app.yomu.data.GalleryCmsSource
import app.yomu.data.GalleryDetail
import app.yomu.data.HdPornComicsSource
import app.yomu.data.Hentai2ReadSource
import app.yomu.data.HentaiForceSource
import app.yomu.data.HentaiHereSource
import app.yomu.data.HentaiPawSource
import app.yomu.data.ILikeComixSource
import app.yomu.data.LusciousSource
import app.yomu.data.MangaDexSource
import app.yomu.data.MultpornSource
import app.yomu.data.MusesSource
import app.yomu.data.MyHentaiGallerySource
import app.yomu.data.NHentaiSource
import app.yomu.data.NHentaiXxxSource
import app.yomu.data.NineHentaiSource
import app.yomu.data.PageRef
import app.yomu.data.PururinSource
import app.yomu.data.SearchSpec
import app.yomu.data.Source
import app.yomu.data.SourceException
import app.yomu.data.Store
import app.yomu.data.SyncEngine
import app.yomu.data.SyncHost
import app.yomu.data.SyncState
import app.yomu.data.Tag
import app.yomu.data.ThreeHentaiSource
import app.yomu.data.XyzComicsSource
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** A screen pushed on top of the home tabs. */
sealed class Entry {
    val key: String = UUID.randomUUID().toString()
    abstract fun close()

    class Browse(val model: BrowseModel) : Entry() {
        override fun close() = model.close()
    }

    class Detail(val model: DetailModel) : Entry() {
        override fun close() = model.close()
    }

    class Reader(val model: ReaderModel) : Entry() {
        override fun close() = model.close()
    }
}

/** A titled block of sites in the site picker. */
class SourceGroup(val title: String, val sources: List<Source>)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val store = Store(app)

    /** Keeps favourites, history and tags the same on the person's other devices, over their own Wi-Fi. */
    val sync = SyncEngine(object : SyncHost {
        // Lets other devices on the Wi-Fi reach this one while sync is listening. Without it many phones drop those packets.
        // A lock that keeps the Wi-Fi radio fully awake was tried as well and measured on a real phone: it changed nothing
        // (about one connection in five to the phone still failed), so it is not used. The engine retries instead.
        private val wifiLock = runCatching {
            (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("yomu-sync").apply { setReferenceCounted(false) }
        }.getOrNull()

        override val deviceName: String
            get() = runCatching { Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: Build.MODEL.orEmpty().ifBlank { "Phone" }

        override fun loadConfig(): String = store.syncConfig

        override fun saveConfig(text: String) {
            store.syncConfig = text
        }

        override suspend fun merge(remote: SyncState?): SyncState = withContext(Dispatchers.Main.immediate) { store.syncMerge(remote) }

        override fun listening(on: Boolean) {
            runCatching { if (on) wifiLock?.acquire() else if (wifiLock?.isHeld == true) wifiLock.release() }
        }
    })

    init {
        store.onChange = { sync.poke() }
    }

    /**
     * Every site the app can read, in the order and groups the site picker shows them.
     * Adding or removing a site is one entry here; the picker and settings follow.
     */
    val sourceGroups: List<SourceGroup> = listOf(
        SourceGroup(
            "Doujinshi and manga",
            listOf(
                EHentaiSource(), NHentaiSource(), GalleryCmsSource.imHentai(), GalleryCmsSource.hentaiFox(), GalleryCmsSource.asmHentai(),
                PururinSource(), ThreeHentaiSource(), HentaiForceSource(), HentaiPawSource(), NineHentaiSource(), NHentaiXxxSource(),
                DoujinSexySource(), DoujinsSource(), LusciousSource(), MyHentaiGallerySource(),
            ),
        ),
        SourceGroup("Series with chapters", listOf(Hentai2ReadSource(), HentaiHereSource(), MangaDexSource())),
        SourceGroup(
            "Western comics",
            listOf(
                MusesSource(), ErofusSource(), GalleryCmsSource.comicPorn(), MultpornSource(), HdPornComicsSource(), AllPornComicSource(),
                ILikeComixSource(), XyzComicsSource(), EggPornComicsSource(),
            ),
        ),
    )
    val sources: List<Source> = sourceGroups.flatMap { it.sources }
    fun source(id: String): Source = sources.firstOrNull { it.id == id } ?: sources.first()

    val stack = mutableStateListOf<Entry>()
    var tab by mutableIntStateOf(0)

    val home = BrowseModel(this, source(store.defaultSource), defaultSpec(source(store.defaultSource)))

    fun defaultSpec(s: Source) = SearchSpec(
        sort = s.sorts.first().id,
        language = store.defaultLanguage.takeIf { it in s.languages }.orEmpty(),
    )

    fun start() {
        if (!home.started) home.refresh()
    }

    fun push(e: Entry) {
        stack.add(e)
    }

    fun pop() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex).close()
    }

    fun openGallery(g: Gallery) = push(Entry.Detail(DetailModel(this, g)))

    fun openTag(sourceId: String, tag: Tag) {
        val s = source(sourceId)
        push(Entry.Browse(BrowseModel(this, s, defaultSpec(s).copy(include = listOf(tag))).also { it.refresh() }))
    }

    /** Replaces the detail screen of a container album with a browsable listing of what is inside it. */
    fun openFolder(from: DetailModel, g: Gallery) {
        val s = source(g.sourceId)
        // defaultSpec carries the preferred language, which matters for sites whose chapters come in many languages.
        val model = BrowseModel(this, s, defaultSpec(s).copy(parent = g.id, parentTitle = g.title), album = g).also { it.refresh() }
        val i = stack.indexOfFirst { it is Entry.Detail && it.model === from }
        if (i >= 0) {
            stack[i].close()
            stack[i] = Entry.Browse(model)
        } else push(Entry.Browse(model))
    }

    fun openReader(detail: DetailModel, index: Int) {
        val pages = detail.pages ?: return
        if (pages.count > 0) push(Entry.Reader(ReaderModel(this, pages, index)))
    }

    override fun onCleared() {
        stack.forEach { it.close() }
        home.close()
        store.saveHistory()
        sync.foreground(false)
    }
}

/** [album] is set when this lists what is inside one album (an artist, a series), so it can be saved as a favourite. */
class BrowseModel(private val app: AppViewModel, source: Source, spec: SearchSpec, val album: Gallery? = null) {
    private val scope = newScope()
    var source by mutableStateOf(source)
        private set
    var spec by mutableStateOf(spec)
        private set
    val items = mutableStateListOf<Gallery>()
    var loading by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var ended by mutableStateOf(false)
        private set
    /** Bumped after every loaded page, so the list can ask for more even when a page added nothing. */
    var loads by mutableIntStateOf(0)
        private set
    var started = false
        private set
    val gridState = LazyGridState()

    private var next: String? = null
    private var job: Job? = null
    private var generation = 0
    private val seen = HashSet<String>()

    fun update(newSpec: SearchSpec) {
        spec = newSpec
        refresh()
    }

    fun changeSource(s: Source) {
        if (s.id == source.id) return
        source = s
        // Keep what carries over between sites (search words and tags), reset the rest.
        spec = app.defaultSpec(s).copy(text = spec.text, include = spec.include, exclude = if (s.supportsExclude) spec.exclude else emptyList())
        refresh()
    }

    fun refresh(userPull: Boolean = false) {
        started = true
        generation++
        job?.cancel()
        items.clear()
        seen.clear()
        next = null
        ended = false
        error = null
        refreshing = userPull
        scope.launch { runCatching { gridState.scrollToItem(0) } }
        load()
    }

    fun loadMore() {
        if (loading || ended || error != null || !started) return
        load()
    }

    fun retry() {
        error = null
        load()
    }

    private fun effectiveSpec(): SearchSpec {
        val blocked = app.store.blockedTags.filter { it !in spec.include }
        return if (blocked.isEmpty() || !source.supportsExclude) spec else spec.copy(exclude = (spec.exclude + blocked.take(12)).distinct())
    }

    private fun isBlocked(g: Gallery, blocked: List<Tag>) = g.tags.any { t ->
        blocked.any { b -> b.name == t.name && (b.ns.isEmpty() || b.ns == "tag" || b.ns == t.ns) }
    }

    private fun load() {
        loading = true
        val src = source
        val sp = effectiveSpec()
        val cursor = next
        val gen = generation
        job = scope.launch {
            try {
                val page = src.list(sp, cursor)
                val blocked = app.store.blockedTags.toList()
                for (g in page.items) if (seen.add(g.key) && !isBlocked(g, blocked)) items.add(g)
                next = page.next
                ended = page.next == null
                loads++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Something went wrong."
            } finally {
                // A newer refresh owns these flags once it has started.
                if (gen == generation) {
                    loading = false
                    refreshing = false
                }
            }
        }
    }

    fun close() = scope.cancel()
}

/** The pages of one gallery, fetched in chunks as they are needed. */
class GalleryPages(private val source: Source, val gallery: Gallery, detail: GalleryDetail, private val scope: CoroutineScope) {
    val count = detail.pageCount
    private val chunkSize = detail.chunkSize.coerceAtLeast(1)
    val refs = mutableStateMapOf<Int, PageRef>()
    private val mutex = Mutex()
    private val jobs = HashMap<Int, Deferred<Unit>>()

    init {
        detail.firstPages.forEach { refs[it.index] = it }
    }

    suspend fun ref(index: Int): PageRef {
        refs[index]?.let { return it }
        val chunk = index / chunkSize
        val job = mutex.withLock {
            jobs.getOrPut(chunk) {
                scope.async { source.pages(gallery, chunk).forEach { refs[it.index] = it } }
            }
        }
        try {
            job.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutex.withLock { jobs.remove(chunk) }
            throw e
        }
        return refs[index] ?: run {
            mutex.withLock { jobs.remove(chunk) }
            throw SourceException("Page ${index + 1} could not be found.")
        }
    }

    fun ensure(index: Int) {
        if (index in 0 until count && refs[index] == null) scope.launch {
            try {
                ref(index)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    suspend fun image(index: Int, attempt: Int): String = source.image(gallery, ref(index), attempt)
}

class DetailModel(private val app: AppViewModel, gallery: Gallery) {
    private val scope = newScope()
    val source: Source = app.source(gallery.sourceId)
    var gallery by mutableStateOf(gallery)
        private set
    var detail by mutableStateOf<GalleryDetail?>(null)
        private set
    var pages by mutableStateOf<GalleryPages?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    val gridState = LazyGridState()

    init {
        load()
    }

    fun load() {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            try {
                val d = source.detail(gallery)
                if (d.isFolder) {
                    app.openFolder(this@DetailModel, d.gallery)
                    return@launch
                }
                gallery = d.gallery
                pages = GalleryPages(source, d.gallery, d, scope)
                detail = d
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Something went wrong."
            } finally {
                loading = false
            }
        }
    }

    fun close() = scope.cancel()
}

sealed interface PageState {
    data object Loading : PageState
    data class Ready(val url: String, val key: String, val attempt: Int) : PageState
    data class Failed(val message: String) : PageState
}

class ReaderModel(private val app: AppViewModel, val pages: GalleryPages, start: Int) {
    private val scope = newScope()
    private val context = app.getApplication<Application>()
    private val imageLoader = context.imageLoader
    val count = pages.count
    val title: String get() = pages.gallery.title
    var current by mutableIntStateOf(start.coerceIn(0, (count - 1).coerceAtLeast(0)))
        private set
    val states = mutableStateMapOf<Int, PageState>()
    val ratios = mutableStateMapOf<Int, Float>()
    val jumps = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** Pages currently on screen; those load through their own image view, so they are not preloaded twice. */
    val visible = HashSet<Int>()
    private val attempts = HashMap<Int, Int>()

    init {
        app.store.recordHistory(pages.gallery, current, persist = true)
    }

    private fun key(index: Int) = "${pages.gallery.key}:$index"

    fun request(index: Int, force: Boolean = false) {
        if (index !in 0 until count) return
        if (!force && states[index] != null) return
        states[index] = PageState.Loading
        val attempt = attempts[index] ?: 0
        scope.launch {
            try {
                val ref = pages.ref(index)
                if (ref.ratio > 0f && ratios[index] == null) ratios[index] = ref.ratio
                val k = key(index)
                // Already in the image cache: no need to ask the site for a fresh link.
                val cached = attempt == 0 && withContext(Dispatchers.IO) {
                    try {
                        imageLoader.diskCache?.openSnapshot(k)?.let { it.close(); true } ?: false
                    } catch (_: Exception) {
                        false
                    }
                }
                val ready = PageState.Ready(if (cached) ref.ref else pages.image(index, attempt), k, attempt)
                states[index] = ready
                if (index !in visible) imageLoader.enqueue(imageRequest(ready))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                states[index] = PageState.Failed(e.message ?: "This page failed to load.")
            }
        }
    }

    fun imageRequest(s: PageState.Ready): ImageRequest =
        ImageRequest.Builder(context).data(s.url).memoryCacheKey(s.key).diskCacheKey(s.key).build()

    /** The image itself failed. Ask the source for an alternative link a couple of times before giving up. */
    fun imageFailed(index: Int, attempt: Int) {
        if ((attempts[index] ?: 0) != attempt) return
        attempts[index] = attempt + 1
        if (attempt < 2) request(index, force = true) else states[index] = PageState.Failed("This page failed to load.")
    }

    fun retry(index: Int) {
        attempts[index] = (attempts[index] ?: 0) + 1
        request(index, force = true)
    }

    fun onPage(index: Int) {
        if (index !in 0 until count) return
        current = index
        app.store.recordHistory(pages.gallery, index, persist = index % 5 == 0)
        for (i in index + 1..index + 3) request(i)
    }

    fun jump(index: Int) {
        jumps.tryEmit(index.coerceIn(0, (count - 1).coerceAtLeast(0)))
    }

    fun close() {
        app.store.saveHistory()
        scope.cancel()
    }
}
