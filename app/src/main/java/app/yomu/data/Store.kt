package app.yomu.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

data class HistoryEntry(val gallery: Gallery, val page: Int, val time: Long)

/**
 * Everything the app remembers: favourites, history, saved tags and settings.
 * It stays on the phone, and goes to the person's other devices only if they turn sync on.
 */
class Store(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("yomu", Context.MODE_PRIVATE)

    /** When favourites, tags and shared settings last changed, and what was removed. Sync needs both. */
    private val meta = SyncMeta.fromJson(prefs.getString("syncMeta", "") ?: "")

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
    var listLayout: Boolean by boolPref("listLayout", true)
    var ageConfirmed: Boolean by boolPref("ageConfirmed", false)
    var secure: Boolean by boolPref("secure", false)
    /** Ids of the sites left out of the site menu, separated by commas. */
    private var hiddenSourceIds: String by hiddenPref

    /** The sync engine's own settings: this device's id, the shared key and the devices it has met. */
    var syncConfig: String
        get() = prefs.getString("syncConfig", "") ?: ""
        set(value) {
            prefs.edit().putString("syncConfig", value).apply()
        }

    fun isSourceHidden(id: String): Boolean = id in hiddenSourceIds.split(',')

    fun setSourceHidden(id: String, hidden: Boolean) {
        val ids = hiddenSourceIds.split(',').filter { it.isNotEmpty() && it != id }
        hiddenSourceIds = (if (hidden) ids + id else ids).joinToString(",")
    }

    init {
        runCatching {
            val arr = JSONArray(prefs.getString("favorites", "[]"))
            for (i in 0 until arr.length()) favorites += SyncCodec.galleryFromJson(arr.getJSONObject(i))
        }
        runCatching {
            val arr = JSONArray(prefs.getString("history", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history += HistoryEntry(SyncCodec.galleryFromJson(o.getJSONObject("g")), o.optInt("p"), o.optLong("t"))
            }
        }
        favTags += loadTags("favTags")
        blockedTags += loadTags("blockedTags")
        // Things saved before sync existed get a change time once, so they can be told apart from later changes.
        if (SyncCodec.adopt(meta, favorites, favTags, blockedTags)) prefs.edit().putString("syncMeta", meta.toJson()).apply()
    }

    private inner class StringPref(private val key: String, def: String, private val shared: Boolean = false) : ReadWriteProperty<Any?, String> {
        private val state = mutableStateOf(prefs.getString(key, def) ?: def)
        override fun getValue(thisRef: Any?, property: KProperty<*>): String = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            if (state.value == value) return
            state.value = value
            val e = prefs.edit().putString(key, value)
            if (shared) {
                meta.touch(SyncState.SETTINGS, key, System.currentTimeMillis())
                e.putString("syncMeta", meta.toJson())
            }
            e.apply()
            if (shared) onChange()
        }

        /** Takes a value that came from another device, without marking it as changed here. */
        fun fromSync(value: String, e: SharedPreferences.Editor) {
            if (state.value == value) return
            state.value = value
            e.putString(key, value)
        }
    }

    private fun boolPref(key: String, def: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        private val state = mutableStateOf(prefs.getBoolean(key, def))
        override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
            state.value = value
            prefs.edit().putBoolean(key, value).apply()
        }
    }

    private fun loadTags(key: String): List<Tag> = runCatching {
        val arr = JSONArray(prefs.getString(key, "[]"))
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
        prefs.edit().putString("favorites", favoritesJson()).putString("syncMeta", meta.toJson()).apply()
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
        prefs.edit().putString("history", historyJson()).putString("syncMeta", meta.toJson()).apply()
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
        prefs.edit().putString(key, tagsJson(list)).putString("syncMeta", meta.toJson()).apply()
        onChange()
    }

    /**
     * For sync. Merges what another device has into this one and returns the result; with null it only returns
     * what this device has. Must run on the main thread, in one go, so nothing changed in between is lost.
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
        val e = prefs.edit()
        u.settings["defaultLanguage"]?.let { languagePref.fromSync(it, e) }
        u.settings["hiddenSources"]?.let { hiddenPref.fromSync(it, e) }
        e.putString("favorites", favoritesJson()).putString("history", historyJson())
            .putString("favTags", tagsJson(favTags)).putString("blockedTags", tagsJson(blockedTags))
            .putString("syncMeta", meta.toJson()).apply()
    }
}
