package app.homebroadcast.data

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Persists per-speaker selection + broadcast volume and manually added speakers. */
class SpeakerPrefs(context: Context) {
    private val sp = context.getSharedPreferences("speakers", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun isSelected(id: String): Boolean = sp.getBoolean("sel:$id", true)

    fun setSelected(id: String, selected: Boolean) {
        sp.edit().putBoolean("sel:$id", selected).apply()
    }

    fun volumePercent(id: String): Int =
        sp.getInt("vol:$id", DEFAULT_VOLUME_PERCENT).coerceIn(0, 100)

    fun setVolumePercent(id: String, percent: Int) {
        sp.edit().putInt("vol:$id", percent.coerceIn(0, 100)).apply()
    }

    /** When true (default), releasing the record button broadcasts immediately. */
    fun autoBroadcastOnRelease(): Boolean = sp.getBoolean("auto_broadcast", true)

    fun setAutoBroadcastOnRelease(enabled: Boolean) {
        sp.edit().putBoolean("auto_broadcast", enabled).apply()
    }

    fun manualSpeakers(): List<ManualSpeaker> {
        val raw = sp.getString("manual", null) ?: return emptyList()
        return try {
            json.decodeFromString<List<ManualSpeaker>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveManualSpeakers(list: List<ManualSpeaker>) {
        sp.edit().putString("manual", json.encodeToString(list)).apply()
    }

    companion object {
        const val DEFAULT_VOLUME_PERCENT = 70
    }
}
