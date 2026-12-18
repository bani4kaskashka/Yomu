package app.yomu.data

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/*
 * What devices exchange when they sync, and how two copies become one.
 * Plain Kotlin with no Android or desktop classes: the Android app and the PC app use the same file.
 *
 * Every synced thing carries the time it last changed. When two devices disagree, the newer change wins.
 * A removal is kept as a record too ("gone"), otherwise the thing would come back from the other device.
 */

/** One synced thing: when it last changed, whether that change was a removal, and its content. */
class SyncItem(val time: Long, val gone: Boolean, val value: String)

/** Everything one device has to offer, as named sections of keyed items. */
class SyncState {
    val sections = LinkedHashMap<String, MutableMap<String, SyncItem>>()

    fun section(name: String): MutableMap<String, SyncItem> = sections.getOrPut(name) { HashMap() }

    fun toJson(): JSONObject {
        val root = JSONObject().put("v", 1)
        for ((name, items) in sections) {
            val o = JSONObject()
            for ((key, item) in items) {
                val e = JSONObject().put("t", item.time)
                if (item.gone) e.put("x", 1) else e.put("d", item.value)
                o.put(key, e)
            }
            root.put(name, o)
        }
        return root
    }

    /**
     * A fingerprint of what is here and when it changed. Two devices with the same fingerprint have nothing to tell each other.
     * Contents are left out on purpose: the same thing can be written down slightly differently on two devices.
     */
    fun digest(): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (name in sections.keys.sorted()) {
            val items = sections.getValue(name)
            for (key in items.keys.sorted()) {
                val item = items.getValue(key)
                md.update("$name\n$key\n${item.time}\n${if (item.gone) 1 else 0}\n".toByteArray())
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** No change may claim to come from the future, or a device with a wrong clock would win every disagreement from then on. */
    fun clamped(now: Long): SyncState {
        val limit = now + 10 * 60 * 1000L
        val out = SyncState()
        for ((name, items) in sections) {
            val target = out.section(name)
            for ((key, item) in items) target[key] = if (item.time > limit) SyncItem(limit, item.gone, item.value) else item
        }
        return out
    }

    companion object {
        const val FAV = "fav"
        const val HIST = "hist"
        const val FAV_TAGS = "favTags"
        const val BLOCKED_TAGS = "blockedTags"
        const val SETTINGS = "settings"
        val ALL = listOf(FAV, HIST, FAV_TAGS, BLOCKED_TAGS, SETTINGS)

        /** Reads what another device sent. Anything unknown or malformed is skipped, never trusted. */
        fun fromJson(root: JSONObject): SyncState {
            val out = SyncState()
            for (name in ALL) {
                val o = root.optJSONObject(name) ?: continue
                val target = out.section(name)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val e = o.optJSONObject(key) ?: continue
                    val time = e.optLong("t", -1)
                    if (key.isEmpty() || key.length > 600 || time < 0) continue
                    val gone = e.optInt("x", 0) == 1
                    target[key] = SyncItem(time, gone, if (gone) "" else e.optString("d"))
                }
            }
            return out
        }
    }
}

object SyncMerge {
    const val HISTORY_LIMIT = 300
    /** Removals are remembered this long. A device that stays away longer may bring removed things back. */
    const val KEEP_REMOVALS_MS = 180L * 24 * 60 * 60 * 1000

    /** True when [theirs] should replace [mine]: it is newer, or equally old and a removal. An exact tie keeps mine. */
    fun replaces(theirs: SyncItem, mine: SyncItem): Boolean =
        theirs.time > mine.time || (theirs.time == mine.time && theirs.gone && !mine.gone)

    /** Merges [theirs] into a copy of [mine]. Neither argument is changed. The same result comes out on both devices. */
    fun merge(mine: SyncState, theirs: SyncState, now: Long): SyncState {
        val out = SyncState()
        for (name in SyncState.ALL) {
            val target = out.section(name)
            mine.sections[name]?.let { target.putAll(it) }
            theirs.sections[name]?.forEach { (key, item) ->
                val have = target[key]
                if (have == null || replaces(item, have)) target[key] = item
            }
        }
        return tidy(out, now)
    }

    /** Drops removals that are too old to matter and keeps the history to its usual length. */
    fun tidy(state: SyncState, now: Long): SyncState {
        for (items in state.sections.values) {
            items.entries.removeAll { it.value.gone && it.value.time < now - KEEP_REMOVALS_MS }
        }
        val hist = state.section(SyncState.HIST)
        val live = hist.entries.filter { !it.value.gone }
        if (live.size > HISTORY_LIMIT) {
            val drop = live.sortedWith(compareByDescending<Map.Entry<String, SyncItem>> { it.value.time }.thenBy { it.key }).drop(HISTORY_LIMIT)
            for (e in drop) hist.remove(e.key)
        }
        return state
    }
}

/**
 * The change times of favourites, tags and settings, and the record of what was removed.
 * The app's own lists stay as they were; this sits next to them.
 */
class SyncMeta {
    /** "section|key" to the time that thing was added or last changed. */
    val times = HashMap<String, Long>()
    /** "section|key" to the time that thing was removed. */
    val gone = HashMap<String, Long>()

    fun touch(section: String, key: String, now: Long) {
        times["$section|$key"] = now
        gone.remove("$section|$key")
    }

    fun remove(section: String, key: String, now: Long) {
        times.remove("$section|$key")
        gone["$section|$key"] = now
    }

    fun time(section: String, key: String): Long? = times["$section|$key"]

    fun toJson(): String {
        val t = JSONObject()
        for ((k, v) in times) t.put(k, v)
        val x = JSONObject()
        for ((k, v) in gone) x.put(k, v)
        return JSONObject().put("t", t).put("x", x).toString()
    }

    companion object {
        fun fromJson(text: String): SyncMeta {
            val meta = SyncMeta()
            val root = runCatching { JSONObject(text) }.getOrNull() ?: return meta
            fun read(o: JSONObject?, into: MutableMap<String, Long>) {
                if (o == null) return
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    into[k] = o.optLong(k)
                }
            }
            read(root.optJSONObject("t"), meta.times)
            read(root.optJSONObject("x"), meta.gone)
            return meta
        }
    }
}

/** Turns the app's lists into a [SyncState] and back. */
object SyncCodec {
    /**
     * Things saved before sync existed have no change time. They get a very old one, in today's order,
     * so any real change made later on any device wins over them.
     */
    private const val OLD_FAVOURITE = 1_000_000L
    private const val OLD_TAG = 1_000L

    /** The name a tag is synced under: its label the way the app reads it back from storage. */
    fun tagKey(t: Tag): String = Tag.parse(t.label).label

    fun galleryToJson(g: Gallery): JSONObject = JSONObject()
        .put("s", g.sourceId).put("id", g.id).put("tk", g.token).put("t", g.title).put("th", g.thumb)
        .put("c", g.category).put("l", g.language).put("p", g.pages).put("r", g.rating.toDouble())
        .put("f", g.favorites).put("d", g.posted).put("u", g.uploader)
        .put("tags", JSONArray(g.tags.take(40).map { it.label }))

    fun galleryFromJson(o: JSONObject): Gallery {
        val tags = o.optJSONArray("tags")
        return Gallery(
            sourceId = o.optString("s"), id = o.optString("id"), token = o.optString("tk"), title = o.optString("t"),
            thumb = o.optString("th"), category = o.optString("c"), language = o.optString("l"), pages = o.optInt("p"),
            rating = o.optDouble("r", -1.0).toFloat(), favorites = o.optInt("f", -1), posted = o.optString("d"),
            uploader = o.optString("u"),
            tags = if (tags == null) emptyList() else (0 until tags.length()).map { Tag.parse(tags.getString(it)) },
        )
    }

    /** Gives a change time to everything that has none yet. Returns true if [meta] changed and must be saved. */
    fun adopt(meta: SyncMeta, favorites: List<Gallery>, favTags: List<Tag>, blockedTags: List<Tag>): Boolean {
        var changed = false
        fun give(section: String, key: String, time: Long) {
            if (meta.time(section, key) == null) {
                meta.times["$section|$key"] = time
                changed = true
            }
        }
        favorites.forEachIndexed { i, g -> give(SyncState.FAV, g.key, (OLD_FAVOURITE - i).coerceAtLeast(OLD_TAG * 2)) }
        favTags.forEachIndexed { i, t -> give(SyncState.FAV_TAGS, tagKey(t), OLD_TAG + i) }
        blockedTags.forEachIndexed { i, t -> give(SyncState.BLOCKED_TAGS, tagKey(t), OLD_TAG + i) }
        return changed
    }

    /** [settings] holds every setting that may be shared. Only the ones changed since sync exists are sent. */
    fun pack(
        favorites: List<Gallery>,
        history: List<HistoryEntry>,
        favTags: List<Tag>,
        blockedTags: List<Tag>,
        settings: Map<String, String>,
        meta: SyncMeta,
    ): SyncState {
        val state = SyncState()
        for (name in SyncState.ALL) state.section(name)
        for ((k, time) in meta.gone) {
            val cut = k.indexOf('|')
            if (cut <= 0) continue
            val name = k.substring(0, cut)
            if (name in SyncState.ALL) state.section(name)[k.substring(cut + 1)] = SyncItem(time, true, "")
        }
        fun live(section: String, key: String, time: Long, value: String) {
            val target = state.section(section)
            val removed = target[key]
            // A removal only stands if it happened after the thing was last added.
            if (removed == null || removed.time < time) target[key] = SyncItem(time, false, value)
        }
        favorites.forEachIndexed { i, g ->
            live(SyncState.FAV, g.key, meta.time(SyncState.FAV, g.key) ?: (OLD_FAVOURITE - i).coerceAtLeast(OLD_TAG * 2), galleryToJson(g).toString())
        }
        for (h in history) {
            live(SyncState.HIST, h.gallery.key, h.time, JSONObject().put("g", galleryToJson(h.gallery)).put("p", h.page).toString())
        }
        favTags.forEachIndexed { i, t -> live(SyncState.FAV_TAGS, tagKey(t), meta.time(SyncState.FAV_TAGS, tagKey(t)) ?: (OLD_TAG + i), "") }
        blockedTags.forEachIndexed { i, t -> live(SyncState.BLOCKED_TAGS, tagKey(t), meta.time(SyncState.BLOCKED_TAGS, tagKey(t)) ?: (OLD_TAG + i), "") }
        for ((key, value) in settings) {
            val time = meta.time(SyncState.SETTINGS, key) ?: continue
            live(SyncState.SETTINGS, key, time, value)
        }
        return state
    }

    class Unpacked(
        val favorites: List<Gallery>,
        val history: List<HistoryEntry>,
        val favTags: List<Tag>,
        val blockedTags: List<Tag>,
        val settings: Map<String, String>,
        val meta: SyncMeta,
    )

    /** The lists as the app shows them: favourites and history newest first, tags in the order they were added. */
    fun unpack(state: SyncState): Unpacked {
        val meta = SyncMeta()
        for (name in SyncState.ALL) {
            state.sections[name]?.forEach { (key, item) -> if (item.gone) meta.gone["$name|$key"] = item.time }
        }
        fun liveOf(name: String) = state.sections[name].orEmpty().entries.filter { !it.value.gone }
        val newestFirst = compareByDescending<Map.Entry<String, SyncItem>> { it.value.time }.thenBy { it.key }
        val oldestFirst = compareBy<Map.Entry<String, SyncItem>> { it.value.time }.thenBy { it.key }

        val favorites = ArrayList<Gallery>()
        for (e in liveOf(SyncState.FAV).sortedWith(newestFirst)) {
            val g = runCatching { galleryFromJson(JSONObject(e.value.value)) }.getOrNull() ?: continue
            // The content must be the thing its key names. Nothing else is filtered, so no saved entry of the person's own is ever dropped here.
            if (g.key != e.key) continue
            favorites += g
            meta.times["${SyncState.FAV}|${e.key}"] = e.value.time
        }
        val history = ArrayList<HistoryEntry>()
        for (e in liveOf(SyncState.HIST).sortedWith(newestFirst)) {
            val o = runCatching { JSONObject(e.value.value) }.getOrNull() ?: continue
            val g = runCatching { galleryFromJson(o.getJSONObject("g")) }.getOrNull() ?: continue
            // The content must be the thing its key names. Nothing else is filtered, so no saved entry of the person's own is ever dropped here.
            if (g.key != e.key) continue
            history += HistoryEntry(g, o.optInt("p").coerceAtLeast(0), e.value.time)
        }
        fun tags(name: String): List<Tag> {
            val out = LinkedHashMap<String, Tag>()
            for (e in liveOf(name).sortedWith(oldestFirst)) {
                val t = Tag.parse(e.key)
                if (t.name.isEmpty() || t.label in out) continue
                out[t.label] = t
                meta.times["$name|${t.label}"] = e.value.time
            }
            return out.values.toList()
        }
        val favTags = tags(SyncState.FAV_TAGS)
        val blockedTags = tags(SyncState.BLOCKED_TAGS)
        val settings = LinkedHashMap<String, String>()
        for (e in liveOf(SyncState.SETTINGS)) {
            settings[e.key] = e.value.value
            meta.times["${SyncState.SETTINGS}|${e.key}"] = e.value.time
        }
        return Unpacked(favorites, history, favTags, blockedTags, settings, meta)
    }
}
