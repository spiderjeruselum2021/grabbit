package com.sharad.grabbit

import android.content.Context

enum class Mode { VIDEO, AUDIO }

data class DlOptions(
    val mode: Mode = Mode.VIDEO,
    val maxHeight: Int? = null,
    val audioFormat: String = "best",
    val subtitles: Boolean = false,
    val playlist: Boolean = false,
    val bitrateKbps: Int? = null,
    val autoBitrate: Boolean = false,
) {
    fun label(): String = when (mode) {
        Mode.VIDEO -> "Video · " + (maxHeight?.let { "${it}p" } ?: "Best") +
            (if (subtitles) " · subs" else "") + (if (playlist) " · playlist" else "")
        Mode.AUDIO -> "Audio · " + (if (audioFormat == "best") "Original" else audioFormat.uppercase()) +
            (bitrateKbps?.let { " · $it kbps" } ?: if (autoBitrate) " · Auto" else "") + (if (playlist) " · playlist" else "")
    }
}

/** Remembers the last options you used. */
object OptionsStore {
    private fun prefs(c: Context) = c.getSharedPreferences("options", Context.MODE_PRIVATE)

    fun load(c: Context): DlOptions {
        val p = prefs(c)
        return DlOptions(
            mode = if (p.getString("mode", "VIDEO") == "AUDIO") Mode.AUDIO else Mode.VIDEO,
            maxHeight = p.getInt("height", 0).takeIf { it > 0 },
            audioFormat = p.getString("audio", "best") ?: "best",
            subtitles = p.getBoolean("subs", false),
            playlist = p.getBoolean("playlist", false),
        )
    }

    fun save(c: Context, o: DlOptions) {
        prefs(c).edit()
            .putString("mode", o.mode.name)
            .putInt("height", o.maxHeight ?: 0)
            .putString("audio", o.audioFormat)
            .putBoolean("subs", o.subtitles)
            .putBoolean("playlist", o.playlist)
            .apply()
    }
}
