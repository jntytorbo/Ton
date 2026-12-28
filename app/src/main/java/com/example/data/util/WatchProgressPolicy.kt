package com.example.data.util

import java.util.Locale
import org.json.JSONObject

data class WatchProgressEntry(
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtMs: Long = 0L
) {
    val progressFraction: Float
        get() = WatchProgressPolicy.computeProgressFraction(positionMs, durationMs)
}

object WatchProgressPolicy {
    const val PREFS_KEY_WATCH_PROGRESS = "watch_progress_v1"
    const val MAX_ENTRIES = 200
    const val MIN_RECORD_POSITION_MS = 1_000L
    private const val COMPLETED_THRESHOLD = 0.98
    private const val MIN_VISIBLE_FRACTION = 0.02f

    fun normalizeSceneKey(sceneId: String?): String {
        return sceneId?.trim()?.lowercase(Locale.US).orEmpty()
    }

    fun shouldRecord(positionMs: Long, durationMs: Long): Boolean {
        return positionMs >= MIN_RECORD_POSITION_MS && durationMs > 0L
    }

    fun computeProgressFraction(positionMs: Long, durationMs: Long): Float {
        if (positionMs < MIN_RECORD_POSITION_MS || durationMs <= 0L) return 0f
        val raw = positionMs.toDouble() / durationMs.toDouble()
        return when {
            raw >= COMPLETED_THRESHOLD -> 1f
            raw <= 0.0 -> 0f
            else -> raw.toFloat().coerceIn(MIN_VISIBLE_FRACTION, 0.99f)
        }
    }

    fun serialize(entries: Map<String, WatchProgressEntry>): String {
        val root = JSONObject()
        entries.entries
            .filter { (key, value) -> key.isNotBlank() && shouldRecord(value.positionMs, value.durationMs) }
            .sortedByDescending { it.value.updatedAtMs }
            .take(MAX_ENTRIES)
            .forEach { (key, value) ->
                val item = JSONObject()
                    .put("p", value.positionMs)
                    .put("d", value.durationMs)
                    .put("u", value.updatedAtMs)
                root.put(normalizeSceneKey(key), item)
            }
        return root.toString()
    }

    fun deserialize(rawJson: String?): Map<String, WatchProgressEntry> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(rawJson)
            val result = LinkedHashMap<String, WatchProgressEntry>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val key = normalizeSceneKey(rawKey)
                val item = root.optJSONObject(rawKey) ?: continue
                val pos = item.optLong("p", 0L).coerceAtLeast(0L)
                val dur = item.optLong("d", 0L).coerceAtLeast(0L)
                val updated = item.optLong("u", 0L).coerceAtLeast(0L)
                if (key.isNotEmpty() && shouldRecord(pos, dur)) {
                    result[key] = WatchProgressEntry(
                        positionMs = pos.coerceAtMost(dur),
                        durationMs = dur,
                        updatedAtMs = updated
                    )
                }
            }
            result
        }.getOrDefault(emptyMap())
    }
}
