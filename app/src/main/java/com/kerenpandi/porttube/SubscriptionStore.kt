package com.kerenpandi.porttube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local-only channel subscriptions. This never calls YouTube account APIs.
 * The "channels" preference key is intentionally kept for compatibility with
 * earlier PortTube builds that already stored subscribed channel URLs.
 */
object SubscriptionStore {
    private const val PREFS = "porttube_subs"
    private const val KEY_CHANNELS = "channels"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getAll(context: Context): Set<String> =
        HashSet(prefs(context).getStringSet(KEY_CHANNELS, emptySet()) ?: emptySet())

    fun contains(context: Context, url: String): Boolean = getAll(context).contains(url)

    fun add(context: Context, url: String) {
        val channels = getAll(context).toMutableSet()
        channels.add(url)
        prefs(context).edit().putStringSet(KEY_CHANNELS, channels).apply()
    }

    fun remove(context: Context, url: String) {
        val channels = getAll(context).toMutableSet()
        channels.remove(url)
        prefs(context).edit().putStringSet(KEY_CHANNELS, channels).apply()
    }

    fun toggle(context: Context, url: String): Boolean {
        val wasSubscribed = contains(context, url)
        if (wasSubscribed) remove(context, url) else add(context, url)
        return !wasSubscribed
    }

    fun exportJson(context: Context): String {
        val root = JSONObject()
            .put("format", "PortTubeSubscriptions")
            .put("version", 1)
            .put("channels", JSONArray(getAll(context).sorted()))
        return root.toString(2)
    }

    /** Returns the number of valid channel URLs imported. Existing entries are preserved. */
    fun importJson(context: Context, json: String): Int {
        val root = JSONObject(json)
        require(root.optString("format") == "PortTubeSubscriptions") {
            "File bukan backup langganan PortTube"
        }
        val array = root.optJSONArray("channels") ?: JSONArray()
        val channels = getAll(context).toMutableSet()
        var added = 0
        for (i in 0 until array.length()) {
            val url = array.optString(i).trim()
            if (url.startsWith("https://www.youtube.com/") ||
                url.startsWith("https://youtube.com/") ||
                url.startsWith("https://m.youtube.com/")) {
                if (channels.add(url)) added++
            }
        }
        prefs(context).edit().putStringSet(KEY_CHANNELS, channels).apply()
        return added
    }

    /**
     * Impor otomatis: mendukung backup PortTube, ekspor resmi akun YouTube
     * (Google Takeout "subscriptions.json" / subscription_manager), backup NewPipe,
     * dan XML subscription_manager lama. Kembalikan jumlah channel baru yang masuk.
     */
    fun importAuto(context: Context, text: String): Int {
        val trimmed = text.trim()
        if (trimmed.startsWith("<")) return importXml(context, trimmed)
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) return importAnyJson(context, trimmed)
        throw IllegalArgumentException("Format file tidak dikenali")
    }

    private fun channelIdUrl(id: String): String? {
        val t = id.trim()
        return if (t.startsWith("UC") && t.length >= 22) "https://www.youtube.com/channel/$t" else null
    }

    private fun cleanUrl(raw: String): String? {
        var url = raw.trim()
        if (url.isEmpty()) return null
        if (url.startsWith("//")) url = "https:$url"
        if (!(url.startsWith("https://www.youtube.com/") ||
                url.startsWith("https://youtube.com/") ||
                url.startsWith("https://m.youtube.com/"))) return null
        for (suffix in listOf("/videos", "/streams", "/featured", "/community", "/shorts", "/live", "/playlists", "/about")) {
            if (url.endsWith(suffix)) url = url.removeSuffix(suffix)
        }
        return url
    }

    private fun extractUrl(item: JSONObject): String? {
        for (key in listOf("url", "channelUrl", "activityUrl")) {
            cleanUrl(item.optString(key))?.let { return it }
        }
        val snippet = item.optJSONObject("snippet")
        val resourceId = item.optJSONObject("resourceId") ?: snippet?.optJSONObject("resourceId")
        val ids = ArrayList<String>()
        resourceId?.optString("channelId")?.let { ids.add(it) }
        snippet?.optString("channelId")?.let { ids.add(it) }
        item.optString("channelId").takeIf { it.isNotBlank() }?.let { ids.add(it) }
        for (id in ids) channelIdUrl(id)?.let { return it }
        return null
    }

    private fun importAnyJson(context: Context, json: String): Int {
        val channels = getAll(context).toMutableSet()
        var added = 0
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            try { JSONArray(json) } catch (e2: Exception) { null }
        }
        val items: JSONArray? = when (root) {
            is JSONObject -> {
                if (root.optString("format") == "PortTubeSubscriptions") {
                    return importJson(context, json)
                }
                root.optJSONArray("subscriptions")
                    ?: root.optJSONArray("channels")
                    ?: root.optJSONArray("items")
            }
            is JSONArray -> root
            else -> null
        }
        if (items == null) throw IllegalArgumentException("Tidak ada daftar langganan di file ini")
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val url = extractUrl(item)
            if (url != null && channels.add(url)) added++
        }
        prefs(context).edit().putStringSet(KEY_CHANNELS, channels).apply()
        require(added > 0) { "Tidak ada channel YouTube yang valid di file ini" }
        return added
    }

    private fun importXml(context: Context, xml: String): Int {
        val channels = getAll(context).toMutableSet()
        var added = 0
        val regex = Regex("xmlUrl\\s*=\\s*\\\"([^\\\"]*)\\\"")
        for (match in regex.findAll(xml)) {
            val raw = match.groupValues[1]
            val idx = raw.indexOf("channel_id=")
            if (idx >= 0) {
                val id = raw.substring(idx + "channel_id=".length)
                    .takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' }
                channelIdUrl(id)?.let { if (channels.add(it)) added++ }
            } else {
                cleanUrl(raw)?.let { if (channels.add(it)) added++ }
            }
        }
        prefs(context).edit().putStringSet(KEY_CHANNELS, channels).apply()
        require(added > 0) { "Tidak ada channel YouTube yang valid di file ini" }
        return added
    }
}
