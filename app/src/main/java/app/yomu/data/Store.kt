package app.yomu.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

data class HistoryEntry(val gallery: Gallery, val page: Int, val time: Long)

/** Everything the app remembers, kept on the phone only: favourites, history, saved tags and settings. */
class Store(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("yomu", Context.MODE_PRIVATE)

    val favorites = mutableStateListOf<Gallery>()
    val history = mutableStateListOf<HistoryEntry>()
    val favTags = mutableStateListOf<Tag>()
    val blockedTags = mutableStateListOf<Tag>()

    var readerMode: String by stringPref("readerMode", "vertical")
    var defaultSource: String by stringPref("defaultSource", "eh")
    var defaultLanguage: String by stringPref("defaultLanguage", "")
    var listLayout: Boolean by boolPref("listLayout", true)
    var ageConfirmed: Boolean by boolPref("ageConfirmed", false)
    var secure: Boolean by boolPref("secure", false)
    /** Ids of the sites left out of the site menu, separated by commas. */
    private var hiddenSourceIds: String by stringPref("hiddenSources", "")

    fun isSourceHidden(id: String): Boolean = id in hiddenSourceIds.split(',')

    fun setSourceHidden(id: String, hidden: Boolean) {
        val ids = hiddenSourceIds.split(',').filter { it.isNotEmpty() && it != id }
        hiddenSourceIds = (if (hidden) ids + id else ids).joinToString(",")
    }

    init {
        runCatching {
            val arr = JSONArray(prefs.getString("favorites", "[]"))
            for (i in 0 until arr.length()) favorites += galleryFromJson(arr.getJSONObject(i))
        }
        runCatching {
            val arr = JSONArray(prefs.getString("history", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history += HistoryEntry(galleryFromJson(o.getJSONObject("g")), o.optInt("p"), o.optLong("t"))
            }
        }
        favTags += loadTags("favTags")
        blockedTags += loadTags("blockedTags")
    }

    private fun stringPref(key: String, def: String) = object : ReadWriteProperty<Any?, String> {
        private val state = mutableStateOf(prefs.getString(key, def) ?: def)
        override fun getValue(thisRef: Any?, property: KProperty<*>): String = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            state.value = value
            prefs.edit().putString(key, value).apply()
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

    private fun saveTags(key: String, tags: List<Tag>) {
        prefs.edit().putString(key, JSONArray(tags.map { it.label }).toString()).apply()
    }

    fun isFavorite(g: Gallery) = favorites.any { it.key == g.key }

    fun toggleFavorite(g: Gallery) {
        val i = favorites.indexOfFirst { it.key == g.key }
        if (i >= 0) favorites.removeAt(i) else favorites.add(0, g)
        prefs.edit().putString("favorites", JSONArray(favorites.map { galleryToJson(it) }).toString()).apply()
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
        prefs.edit().putString("history", arr.toString()).apply()
    }

    fun toggleFavTag(t: Tag) {
        if (!favTags.remove(t)) favTags.add(t)
        saveTags("favTags", favTags)
    }

    fun toggleBlockedTag(t: Tag) {
        if (!blockedTags.remove(t)) blockedTags.add(t)
        saveTags("blockedTags", blockedTags)
    }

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
