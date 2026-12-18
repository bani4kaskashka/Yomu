package app.yomu.data

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Where Yomu keeps its files on this computer. */
object Paths {
    private val override: String? = System.getProperty("yomu.home") ?: System.getenv("YOMU_HOME")
    private val home = File(System.getProperty("user.home"))
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /** Settings, favourites and history. */
    val data: File = when {
        override != null -> File(override)
        windows -> File(System.getenv("APPDATA") ?: File(home, "AppData/Roaming").path, "Yomu")
        else -> File(home, ".config/yomu")
    }

    /** The temporary image cache. Safe to delete at any time. */
    val cache: File = when {
        override != null -> File(override, "cache")
        windows -> File(System.getenv("LOCALAPPDATA") ?: File(home, "AppData/Local").path, "Yomu/cache")
        else -> File(home, ".cache/yomu")
    }
}

/** A small settings file: values are kept in memory and written to disk in the background. */
private class Prefs(private val file: File) {
    private val values: JSONObject = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "yomu-store").apply { isDaemon = true } }

    fun string(key: String, def: String): String = synchronized(values) { values.optString(key, def) }
    fun bool(key: String, def: Boolean): Boolean = synchronized(values) { values.optBoolean(key, def) }

    fun put(key: String, value: Any) = put(mapOf(key to value))

    /** Several values at once, so they reach the disk together or not at all. */
    fun put(all: Map<String, Any>) {
        if (all.isEmpty()) return
        val text = synchronized(values) {
            for ((key, value) in all) values.put(key, value)
            values.toString()
        }
        writer.execute { write(text) }
    }

    private fun write(text: String) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text)
            // Swap the finished file in, so a crash halfway never leaves a broken one behind.
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Waits until everything asked for so far is on disk. */
    fun flush() {
        runCatching { writer.submit {}.get(5, TimeUnit.SECONDS) }
    }
}

data class HistoryEntry(val gallery: Gallery, val page: Int, val time: Long)

/**
 * Everything the app remembers: favourites, history, saved tags and settings.
 * It stays on this computer, and goes to the person's other devices only if they turn sync on.
 */
class Store(dir: File = Paths.data) {
    private val prefs = Prefs(File(dir, "yomu.json"))

    /** When favourites, tags and shared settings last changed, and what was removed. Sync needs both. */
    private val meta = SyncMeta.fromJson(prefs.string("syncMeta", ""))

    /** Called after something that sync shares has changed on this device. */
    var onChange: () -> Unit = {}

    val favorites = mutableStateListOf<Gallery>()
    val history = mutableStateListOf<HistoryEntry>()
    val favTags = mutableStateListOf<Tag>()
    val blockedTags = mutableStateListOf<Tag>()

    private val languagePref = StringPref("defaultLanguage", "", shared = true)
    private val hiddenPref = StringPref("hiddenSources", "", shared = true)

    var readerMode: String by StringPref("readerMode", "vertical")
    var defaultSource: String by StringPref("defaultSource", "eh")
    var defaultLanguage: String by languagePref
    var listLayout: Boolean by boolPref("listLayout", false)
    var ageConfirmed: Boolean by boolPref("ageConfirmed", false)
    /** How wide pages are in scroll mode, as a share of the comfortable reading width. */
    private var readerWidthText: String by StringPref("readerWidth", "1.0")
    var readerWidth: Float
        get() = readerWidthText.toFloatOrNull()?.coerceIn(0.3f, 4f) ?: 1f
        set(value) {
            readerWidthText = value.toString()
        }
    /** Window size from last time, as "width,height,maximized". */
    var window: String by StringPref("window", "")
    /** Ids of the sites left out of the site menu, separated by commas. */
    private var hiddenSourceIds: String by hiddenPref

    /** The sync engine's own settings: this device's id, the shared key and the devices it has met. */
    var syncConfig: String
        get() = prefs.string("syncConfig", "")
        set(value) {
            prefs.put("syncConfig", value)
        }

    fun isSourceHidden(id: String): Boolean = id in hiddenSourceIds.split(',')

    fun setSourceHidden(id: String, hidden: Boolean) {
        val ids = hiddenSourceIds.split(',').filter { it.isNotEmpty() && it != id }
        hiddenSourceIds = (if (hidden) ids + id else ids).joinToString(",")
    }

    init {
        runCatching {
            val arr = JSONArray(prefs.string("favorites", "[]"))
            for (i in 0 until arr.length()) favorites += SyncCodec.galleryFromJson(arr.getJSONObject(i))
        }
        runCatching {
            val arr = JSONArray(prefs.string("history", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history += HistoryEntry(SyncCodec.galleryFromJson(o.getJSONObject("g")), o.optInt("p"), o.optLong("t"))
            }
        }
        favTags += loadTags("favTags")
        blockedTags += loadTags("blockedTags")
        // Things saved before sync existed get a change time once, so they can be told apart from later changes.
        if (SyncCodec.adopt(meta, favorites, favTags, blockedTags)) prefs.put("syncMeta", meta.toJson())
    }

    private inner class StringPref(private val key: String, def: String, private val shared: Boolean = false) : ReadWriteProperty<Any?, String> {
        private val state = mutableStateOf(prefs.string(key, def))
        override fun getValue(thisRef: Any?, property: KProperty<*>): String = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            if (state.value == value) return
            state.value = value
            if (shared) {
                meta.touch(SyncState.SETTINGS, key, System.currentTimeMillis())
                prefs.put(mapOf(key to value, "syncMeta" to meta.toJson()))
                onChange()
            } else prefs.put(key, value)
        }

        /** Takes a value that came from another device, without marking it as changed here. */
        fun fromSync(value: String, out: MutableMap<String, Any>) {
            if (state.value == value) return
            state.value = value
            out[key] = value
        }
    }

    private fun boolPref(key: String, def: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        private val state = mutableStateOf(prefs.bool(key, def))
        override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
            if (state.value == value) return
            state.value = value
            prefs.put(key, value)
        }
    }

    private fun loadTags(key: String): List<Tag> = runCatching {
        val arr = JSONArray(prefs.string(key, "[]"))
        (0 until arr.length()).map { Tag.parse(arr.getString(it)) }
    }.getOrDefault(emptyList())

    private fun tagsJson(tags: List<Tag>): String = JSONArray(tags.map { it.label }).toString()

    private fun favoritesJson(): String = JSONArray(favorites.map { SyncCodec.galleryToJson(it) }).toString()

    private fun historyJson(): String {
        val arr = JSONArray()
        for (h in history) arr.put(JSONObject().put("g", SyncCodec.galleryToJson(h.gallery)).put("p", h.page).put("t", h.time))
        return arr.toString()
    }

    fun isFavorite(g: Gallery) = favorites.any { it.key == g.key }

    fun toggleFavorite(g: Gallery) {
        val i = favorites.indexOfFirst { it.key == g.key }
        val now = System.currentTimeMillis()
        if (i >= 0) {
            favorites.removeAt(i)
            meta.remove(SyncState.FAV, g.key, now)
        } else {
            favorites.add(0, g)
            meta.touch(SyncState.FAV, g.key, now)
        }
        prefs.put(mapOf("favorites" to favoritesJson(), "syncMeta" to meta.toJson()))
        onChange()
    }

    fun historyFor(g: Gallery): HistoryEntry? = history.firstOrNull { it.gallery.key == g.key }

    fun recordHistory(g: Gallery, page: Int, persist: Boolean) {
        val i = history.indexOfFirst { it.gallery.key == g.key }
        val entry = HistoryEntry(g, page, System.currentTimeMillis())
        if (i == 0) history[0] = entry else {
            if (i > 0) history.removeAt(i)
            history.add(0, entry)
        }
        while (history.size > 300) history.removeAt(history.lastIndex)
        // Reading it again undoes an earlier removal.
        meta.gone.remove("${SyncState.HIST}|${g.key}")
        if (persist) saveHistory()
    }

    fun removeHistory(g: Gallery) {
        history.removeAll { it.gallery.key == g.key }
        meta.gone["${SyncState.HIST}|${g.key}"] = System.currentTimeMillis()
        saveHistory()
    }

    fun clearHistory() {
        val now = System.currentTimeMillis()
        for (h in history) meta.gone["${SyncState.HIST}|${h.gallery.key}"] = now
        history.clear()
        saveHistory()
    }

    fun saveHistory() {
        prefs.put(mapOf("history" to historyJson(), "syncMeta" to meta.toJson()))
        onChange()
    }

    fun toggleFavTag(t: Tag) = toggleTag(t, favTags, "favTags", SyncState.FAV_TAGS)

    fun toggleBlockedTag(t: Tag) = toggleTag(t, blockedTags, "blockedTags", SyncState.BLOCKED_TAGS)

    private fun toggleTag(given: Tag, list: MutableList<Tag>, key: String, section: String) {
        // Stored the way it is read back, so the tag keeps one name on every device.
        val t = Tag.parse(given.label)
        val now = System.currentTimeMillis()
        if (list.removeAll { it.label == t.label }) meta.remove(section, t.label, now) else {
            list.add(t)
            meta.touch(section, t.label, now)
        }
        prefs.put(mapOf(key to tagsJson(list), "syncMeta" to meta.toJson()))
        onChange()
    }

    /**
     * For sync. Merges what another device has into this one and returns the result; with null it only returns
     * what this device has. Must run on the UI thread, in one go, so nothing changed in between is lost.
     */
    fun syncMerge(remote: SyncState?): SyncState {
        val now = System.currentTimeMillis()
        val mine = SyncCodec.pack(
            favorites, history, favTags, blockedTags,
            mapOf("defaultLanguage" to defaultLanguage, "hiddenSources" to hiddenSourceIds), meta,
        )
        if (remote == null) return mine
        val before = mine.digest()
        val merged = SyncMerge.merge(mine, remote, now)
        if (merged.digest() != before) take(merged)
        return merged
    }

    private fun take(merged: SyncState) {
        val u = SyncCodec.unpack(merged)
        fun <T> replace(list: MutableList<T>, with: List<T>) {
            if (list.toList() != with) {
                list.clear()
                list.addAll(with)
            }
        }
        replace(favorites, u.favorites)
        replace(history, u.history)
        replace(favTags, u.favTags)
        replace(blockedTags, u.blockedTags)
        meta.times.clear()
        meta.times.putAll(u.meta.times)
        meta.gone.clear()
        meta.gone.putAll(u.meta.gone)
        val out = LinkedHashMap<String, Any>()
        u.settings["defaultLanguage"]?.let { languagePref.fromSync(it, out) }
        u.settings["hiddenSources"]?.let { hiddenPref.fromSync(it, out) }
        out["favorites"] = favoritesJson()
        out["history"] = historyJson()
        out["favTags"] = tagsJson(favTags)
        out["blockedTags"] = tagsJson(blockedTags)
        out["syncMeta"] = meta.toJson()
        prefs.put(out)
    }

    /** Call before the app exits, so the last changes are not lost. */
    fun flush() = prefs.flush()
}
