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

    fun put(key: String, value: Any) {
        val text = synchronized(values) {
            values.put(key, value)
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

/** Everything the app remembers, kept on this computer only: favourites, history, saved tags and settings. */
class Store(dir: File = Paths.data) {
    private val prefs = Prefs(File(dir, "yomu.json"))

    val favorites = mutableStateListOf<Gallery>()
    val history = mutableStateListOf<HistoryEntry>()
    val favTags = mutableStateListOf<Tag>()
    val blockedTags = mutableStateListOf<Tag>()

    var readerMode: String by stringPref("readerMode", "vertical")
    var defaultSource: String by stringPref("defaultSource", "eh")
    var defaultLanguage: String by stringPref("defaultLanguage", "")
    var listLayout: Boolean by boolPref("listLayout", false)
    var ageConfirmed: Boolean by boolPref("ageConfirmed", false)
    /** How wide pages are in scroll mode, as a share of the comfortable reading width. */
    private var readerWidthText: String by stringPref("readerWidth", "1.0")
    var readerWidth: Float
        get() = readerWidthText.toFloatOrNull()?.coerceIn(0.3f, 4f) ?: 1f
        set(value) {
            readerWidthText = value.toString()
        }
    /** Window size from last time, as "width,height,maximized". */
    var window: String by stringPref("window", "")
    /** Ids of the sites left out of the site menu, separated by commas. */
    private var hiddenSourceIds: String by stringPref("hiddenSources", "")

    fun isSourceHidden(id: String): Boolean = id in hiddenSourceIds.split(',')

    fun setSourceHidden(id: String, hidden: Boolean) {
        val ids = hiddenSourceIds.split(',').filter { it.isNotEmpty() && it != id }
        hiddenSourceIds = (if (hidden) ids + id else ids).joinToString(",")
    }

    init {
        runCatching {
            val arr = JSONArray(prefs.string("favorites", "[]"))
            for (i in 0 until arr.length()) favorites += galleryFromJson(arr.getJSONObject(i))
        }
        runCatching {
            val arr = JSONArray(prefs.string("history", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history += HistoryEntry(galleryFromJson(o.getJSONObject("g")), o.optInt("p"), o.optLong("t"))
            }
        }
        favTags += loadTags("favTags")
        blockedTags += loadTags("blockedTags")
    }

    private fun stringPref(key: String, def: String) = object : ReadWriteProperty<Any?, String> {
        private val state = mutableStateOf(prefs.string(key, def))
        override fun getValue(thisRef: Any?, property: KProperty<*>): String = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            if (state.value == value) return
            state.value = value
            prefs.put(key, value)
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

    private fun saveTags(key: String, tags: List<Tag>) {
        prefs.put(key, JSONArray(tags.map { it.label }).toString())
    }

    fun isFavorite(g: Gallery) = favorites.any { it.key == g.key }

    fun toggleFavorite(g: Gallery) {
        val i = favorites.indexOfFirst { it.key == g.key }
        if (i >= 0) favorites.removeAt(i) else favorites.add(0, g)
        prefs.put("favorites", JSONArray(favorites.map { galleryToJson(it) }).toString())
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
        if (persist) saveHistory()
    }

    fun removeHistory(g: Gallery) {
        history.removeAll { it.gallery.key == g.key }
        saveHistory()
    }

    fun clearHistory() {
        history.clear()
        saveHistory()
    }

    fun saveHistory() {
        val arr = JSONArray()
        for (h in history) arr.put(JSONObject().put("g", galleryToJson(h.gallery)).put("p", h.page).put("t", h.time))
        prefs.put("history", arr.toString())
    }

    fun toggleFavTag(t: Tag) {
        if (!favTags.remove(t)) favTags.add(t)
        saveTags("favTags", favTags)
    }

    fun toggleBlockedTag(t: Tag) {
        if (!blockedTags.remove(t)) blockedTags.add(t)
        saveTags("blockedTags", blockedTags)
    }

    /** Call before the app exits, so the last changes are not lost. */
    fun flush() = prefs.flush()

    private fun galleryToJson(g: Gallery): JSONObject = JSONObject()
        .put("s", g.sourceId).put("id", g.id).put("tk", g.token).put("t", g.title).put("th", g.thumb)
        .put("c", g.category).put("l", g.language).put("p", g.pages).put("r", g.rating.toDouble())
        .put("f", g.favorites).put("d", g.posted).put("u", g.uploader)
        .put("tags", JSONArray(g.tags.take(40).map { it.label }))

    private fun galleryFromJson(o: JSONObject): Gallery {
        val tags = o.optJSONArray("tags")
        return Gallery(
            sourceId = o.optString("s"), id = o.optString("id"), token = o.optString("tk"), title = o.optString("t"),
            thumb = o.optString("th"), category = o.optString("c"), language = o.optString("l"), pages = o.optInt("p"),
            rating = o.optDouble("r", -1.0).toFloat(), favorites = o.optInt("f", -1), posted = o.optString("d"),
            uploader = o.optString("u"),
            tags = if (tags == null) emptyList() else (0 until tags.length()).map { Tag.parse(tags.getString(it)) },
        )
    }
}
