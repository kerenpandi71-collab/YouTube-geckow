package com.kerenpandi.porttube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class FavoriteEntry(
    val videoId: String,
    val url: String,
    val title: String,
    val thumbnailUrl: String = "",
    val uploaderName: String = "",
    val durationMs: Long = 0L,
    val updatedAt: Long = 0L
)

object FavoriteStore {
    private const val PREFS = "porttube_likes"
    private const val KEY = "entries_v2"
    private const val LEGACY_KEY = "videos"
    private const val MAX_ITEMS = 200

    @Synchronized
    fun contains(context: Context, videoId: String): Boolean {
        if (videoId.isBlank()) return false
        return getById(context, videoId) != null
    }

    @Synchronized
    fun toggle(context: Context, entry: FavoriteEntry): Boolean {
        val prefs = prefs(context)
        val entries = readAll(prefs).toMutableList()
        val existing = entries.indexOfFirst { it.videoId == entry.videoId }
        val isNowSaved: Boolean
        if (existing >= 0) {
            entries.removeAt(existing)
            isNowSaved = false
        } else {
            entries.add(0, entry.copy(updatedAt = System.currentTimeMillis()))
            isNowSaved = true
        }
        write(prefs, entries)
        return isNowSaved
    }

    @Synchronized
    fun upsert(context: Context, entry: FavoriteEntry) {
        val prefs = prefs(context)
        val entries = readAll(prefs).toMutableList()
        val index = entries.indexOfFirst { it.videoId == entry.videoId }
        if (index < 0) return
        entries[index] = entry.copy(updatedAt = entries[index].updatedAt)
        write(prefs, entries)
    }

    @Synchronized
    fun getAll(context: Context): List<FavoriteEntry> {
        val prefs = prefs(context)
        val entries = readAll(prefs).toMutableList()
        if (entries.isEmpty()) {
            val migrated = migrateLegacy(prefs)
            if (migrated.isNotEmpty()) {
                write(prefs, migrated)
                return migrated.sortedByDescending { it.updatedAt }
            }
        }
        return entries.sortedByDescending { it.updatedAt }
    }

    @Synchronized
    fun remove(context: Context, videoId: String) {
        val prefs = prefs(context)
        val entries = readAll(prefs).filterNot { it.videoId == videoId }
        write(prefs, entries)
    }

    @Synchronized
    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).remove(LEGACY_KEY).apply()
    }

    private fun getById(context: Context, videoId: String): FavoriteEntry? =
        readAll(prefs(context)).firstOrNull { it.videoId == videoId }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readAll(prefs: android.content.SharedPreferences): List<FavoriteEntry> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return parse(raw)
    }

    private fun migrateLegacy(prefs: android.content.SharedPreferences): List<FavoriteEntry> {
        val legacy = prefs.getStringSet(LEGACY_KEY, emptySet()) ?: return emptyList()
        val now = System.currentTimeMillis()
        return legacy.filter { it.isNotBlank() }.mapIndexed { index, id ->
            FavoriteEntry(
                videoId = id,
                url = "https://www.youtube.com/watch?v=$id",
                title = "Video favorit ${index + 1}",
                updatedAt = now - index
            )
        }.sortedByDescending { it.updatedAt }
    }

    private fun parse(raw: String): List<FavoriteEntry> = try {
        val json = JSONArray(raw)
        buildList {
            for (i in 0 until json.length()) {
                val item = json.optJSONObject(i) ?: continue
                val id = item.optString("videoId")
                if (id.isBlank()) continue
                add(
                    FavoriteEntry(
                        videoId = id,
                        url = item.optString("url").ifBlank { "https://www.youtube.com/watch?v=$id" },
                        title = item.optString("title", id),
                        thumbnailUrl = item.optString("thumbnail", ""),
                        uploaderName = item.optString("uploader", ""),
                        durationMs = item.optLong("duration", 0L),
                        updatedAt = item.optLong("updated", 0L)
                    )
                )
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun write(prefs: android.content.SharedPreferences, entries: List<FavoriteEntry>) {
        val json = JSONArray()
        entries.take(MAX_ITEMS).forEach { entry ->
            json.put(JSONObject().apply {
                put("videoId", entry.videoId)
                put("url", entry.url)
                put("title", entry.title)
                put("thumbnail", entry.thumbnailUrl)
                put("uploader", entry.uploaderName)
                put("duration", entry.durationMs)
                put("updated", entry.updatedAt)
            })
        }
        val legacy = prefs.getStringSet(LEGACY_KEY, emptySet()) ?: emptySet()
        val updatedLegacy = LinkedHashSet(legacy)
        entries.take(MAX_ITEMS).forEach { updatedLegacy.add(it.videoId) }
        prefs.edit()
            .putString(KEY, json.toString())
            .putStringSet(LEGACY_KEY, updatedLegacy)
            .apply()
    }
}
