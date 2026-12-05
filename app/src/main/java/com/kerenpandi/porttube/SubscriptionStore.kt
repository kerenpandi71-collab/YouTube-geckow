package com.kerenpandi.porttube

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.zip.ZipInputStream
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
     * Impor dari byte file: mendukung backup NewPipe (.zip berisi newpipe.db),
     * database NewPipe langsung (.db), backup PortTube, ekspor resmi akun YouTube
     * (Google Takeout "subscriptions.json" / CSV / subscription_manager), dan XML.
     * Kembalikan jumlah channel baru yang masuk.
     */
    fun importFile(context: Context, bytes: ByteArray): Int {
        val isZip = bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()
        val isSqlite = bytes.size >= 16 && String(bytes, 0, 15, Charsets.US_ASCII) == "SQLite format 3"
        if (isZip) return importNewPipeZip(context, bytes)
        if (isSqlite) return importNewPipeDbBytes(context, bytes)
        return importAuto(context, String(bytes, Charsets.UTF_8))
    }

    /** Backup NewPipe: ZIP berisi newpipe.db (hasil Ekspor data di aplikasi NewPipe). */
    private fun importNewPipeZip(context: Context, bytes: ByteArray): Int {
        val zipFile = File.createTempFile("newpipe", ".zip", context.cacheDir)
        try {
            zipFile.writeBytes(bytes)
            ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name.substringAfterLast('/') == "newpipe.db") {
                        val dbFile = File.createTempFile("newpipe", ".db", context.cacheDir)
                        dbFile.outputStream().use { zip.copyTo(it) }
                        val added = importNewPipeDbFile(context, dbFile)
                        dbFile.delete()
                        return added
                    }
                    entry = zip.nextEntry
                }
            }
            throw IllegalArgumentException("ZIP ini tidak berisi newpipe.db")
        } finally {
            zipFile.delete()
        }
    }

    private fun importNewPipeDbBytes(context: Context, bytes: ByteArray): Int {
        val dbFile = File.createTempFile("newpipe", ".db", context.cacheDir)
        try {
            dbFile.writeBytes(bytes)
            return importNewPipeDbFile(context, dbFile)
        } finally {
            dbFile.delete()
        }
    }

    /** Baca tabel "subscriptions" database NewPipe: kolom url + service_id (0 = YouTube). */
    private fun importNewPipeDbFile(context: Context, dbFile: File): Int {
        val channels = getAll(context).toMutableSet()
        var added = 0
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val queries = listOf(
                "SELECT url FROM subscriptions WHERE service_id = 0",
                "SELECT url FROM subscriptions"
            )
            for (query in queries) {
                try {
                    db.rawQuery(query, null).use { cursor ->
                        val idx = cursor.getColumnIndexOrThrow("url")
                        while (cursor.moveToNext()) {
                            cleanUrl(cursor.getString(idx) ?: "")?.let { if (channels.add(it)) added++ }
                        }
                    }
                    break
                } catch (e: Exception) {
                    // Coba kueri berikutnya (skema NewPipe bisa berubah).
                }
            }
        } finally {
            db.close()
        }
        prefs(context).edit().putStringSet(KEY_CHANNELS, channels).apply()
        require(added > 0) { "Tidak ada channel YouTube di database NewPipe ini" }
        return added
    }

    /**
     * Impor otomatis dari teks: mendukung backup PortTube, ekspor resmi akun YouTube
     * (Google Takeout "subscriptions.json" / subscription_manager), backup NewPipe,
     * dan XML subscription_manager lama. Kembalikan jumlah channel baru yang masuk.
     */
    fun importAuto(context: Context, text: String): Int {
        val trimmed = text.trim().removePrefix("\uFEFF")
        if (trimmed.startsWith("<")) return importXml(context, trimmed)
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) return importAnyJson(context, trimmed)
        if (trimmed.contains(',') || trimmed.lineSequence().firstOrNull()?.contains("channel", true) == true) {
            return importTakeoutCsv(context, trimmed)
        }
        throw IllegalArgumentException("Format tidak dikenali. Pilih subscriptions.json, subscriptions.csv, atau XML langganan.")
    }

    /**
     * Google Takeout commonly exports YouTube subscriptions as CSV with
     * Channel Id, Channel Url, Channel Title columns.
     */
    private fun importTakeoutCsv(context: Context, csv: String): Int {
        val rows = parseCsv(csv)
        if (rows.isEmpty()) throw IllegalArgumentException("File CSV kosong")

        val header = rows.first().map { it.trim().removePrefix("\uFEFF").lowercase() }
        val hasHeader = header.any { it.contains("channel") || it.contains("url") || it.contains("judul") || it.contains("title") }
        // Header Takeout berbeda-beda bahasa: "Channel Id"/"ID Channel", "Channel Url"/"URL Channel", dst.
        val idIndex = if (hasHeader) {
            header.indexOfFirst { (it.contains("id") && it.contains("channel")) || it == "channelid" || it == "id" }
                .takeIf { it >= 0 } ?: 0
        } else 0
        val urlIndex = if (hasHeader) {
            header.indexOfFirst { it.contains("url") || it.contains("link") }.takeIf { it >= 0 } ?: 1
        } else 1
        val start = if (hasHeader) 1 else 0

        val channels = getAll(context).toMutableSet()
        var added = 0
        for (row in rows.drop(start)) {
            val rawUrl = row.getOrNull(urlIndex)?.trim().orEmpty()
            val rawId = row.getOrNull(idIndex)?.trim().orEmpty()
            val url = cleanUrl(rawUrl)
                ?: channelIdUrl(rawId)
                // Cadangan: scan semua sel baris (tahan header bahasa apa pun).
                ?: row.firstNotNullOfOrNull { cell -> channelIdUrl(cell.trim()) ?: cleanUrl(cell.trim()) }
            if (url != null && channels.add(url)) added++
        }
        require(added > 0) { "Tidak menemukan Channel URL atau Channel ID yang valid di CSV Takeout" }
        prefs(context).edit().putStringSet(KEY_CHANNELS, channels).apply()
        return added
    }

    private fun parseCsv(input: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                c == '"' && quoted && i + 1 < input.length && input[i + 1] == '"' -> {
                    cell.append('"'); i++
                }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> {
                    row.add(cell.toString()); cell.setLength(0)
                }
                (c == '\n' || c == '\r') && !quoted -> {
                    row.add(cell.toString()); cell.setLength(0)
                    if (row.any { it.isNotBlank() }) rows.add(row)
                    row = ArrayList()
                    if (c == '\r' && i + 1 < input.length && input[i + 1] == '\n') i++
                }
                else -> cell.append(c)
            }
            i++
        }
        row.add(cell.toString())
        if (row.any { it.isNotBlank() }) rows.add(row)
        return rows
    }

    private fun channelIdUrl(id: String): String? {
        val t = id.trim()
        return if (t.startsWith("UC") && t.length >= 22) "https://www.youtube.com/channel/$t" else null
    }

    private fun cleanUrl(raw: String): String? {
        var url = raw.trim()
        if (url.isEmpty()) return null
        if (url.startsWith("//")) url = "https:$url"
        if (url.startsWith("http://")) url = "https://" + url.substring("http://".length)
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
