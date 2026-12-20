package com.sharad.vplayer

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.appcompat.app.AppCompatDelegate

data class Video(
    val id: Long,
    val uri: Uri,
    val name: String,
    val path: String?,
    val bucketId: String,
    val folder: String,
    val duration: Long,
    val size: Long,
    val dateAdded: Long,
    val width: Int,
    val height: Int,
) {
    val key: String get() = path ?: uri.toString()
}

data class Folder(val id: String, val name: String, val videos: List<Video>)

/** What the player plays. */
data class PlayItem(val name: String, val uri: Uri, val path: String?) {
    val key: String get() = path ?: uri.toString()
}

object Playlist {
    var items: List<PlayItem> = emptyList()
}

object VideoRepo {
    fun load(ctx: Context): List<Video> {
        val out = ArrayList<Video>()
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val proj = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
        )
        try {
            ctx.contentResolver.query(collection, proj, null, null, null)?.use { c ->
                val iId = c.getColumnIndexOrThrow(proj[0])
                val iName = c.getColumnIndexOrThrow(proj[1])
                val iData = c.getColumnIndexOrThrow(proj[2])
                val iBid = c.getColumnIndexOrThrow(proj[3])
                val iBname = c.getColumnIndexOrThrow(proj[4])
                val iDur = c.getColumnIndexOrThrow(proj[5])
                val iSize = c.getColumnIndexOrThrow(proj[6])
                val iDate = c.getColumnIndexOrThrow(proj[7])
                val iW = c.getColumnIndexOrThrow(proj[8])
                val iH = c.getColumnIndexOrThrow(proj[9])
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    out += Video(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        name = c.getString(iName) ?: "video",
                        path = c.getString(iData),
                        bucketId = c.getString(iBid) ?: "0",
                        folder = c.getString(iBname) ?: "Internal",
                        duration = c.getLong(iDur),
                        size = c.getLong(iSize),
                        dateAdded = c.getLong(iDate),
                        width = c.getInt(iW),
                        height = c.getInt(iH),
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return out
    }
}

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("vplayer", Context.MODE_PRIVATE)

    fun savePos(ctx: Context, key: String, pos: Long, length: Long) {
        sp(ctx).edit().putLong("p:$key", pos).putLong("l:$key", length).apply()
    }

    fun clearPos(ctx: Context, key: String) {
        sp(ctx).edit().remove("p:$key").remove("l:$key").apply()
    }

    fun movePos(ctx: Context, oldKey: String, newKey: String) {
        val s = sp(ctx)
        if (s.getBoolean("w:$oldKey", false)) s.edit().remove("w:$oldKey").putBoolean("w:$newKey", true).apply()
        val p = s.getLong("p:$oldKey", -1L)
        if (p < 0) return
        val l = s.getLong("l:$oldKey", 0L)
        s.edit().remove("p:$oldKey").remove("l:$oldKey").putLong("p:$newKey", p).putLong("l:$newKey", l).apply()
    }

    fun getPos(ctx: Context, key: String): Long = sp(ctx).getLong("p:$key", 0L)

    /** 0..1000, or -1 if never played. */
    fun progress(ctx: Context, key: String, duration: Long): Int {
        val p = sp(ctx).getLong("p:$key", -1L)
        if (p < 0) return -1
        val l = sp(ctx).getLong("l:$key", duration).takeIf { it > 0 } ?: duration
        if (l <= 0) return -1
        return ((p * 1000) / l).toInt().coerceIn(0, 1000)
    }

    var hwDefault: Boolean = true
    var sort: Int = 0
    var viewMode: Int = 0   // 0 list, 1 details, 2 grid
    var folderMode: Int = 0 // 0 all video folders (flat), 1 folder tree

    /** 0 = follow system, 1 = light, 2 = dark, 3 = black (AMOLED) */
    var theme: Int = 0

    fun applyTheme() {
        AppCompatDelegate.setDefaultNightMode(
            when (theme) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2, 3 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    var accent: Int = 0
    val ACCENTS = arrayOf(
        "Blue" to R.style.Accent_Blue, "Teal" to R.style.Accent_Teal, "Green" to R.style.Accent_Green,
        "Orange" to R.style.Accent_Orange, "Red" to R.style.Accent_Red, "Pink" to R.style.Accent_Pink,
        "Purple" to R.style.Accent_Purple, "Indigo" to R.style.Accent_Indigo,
    )

    fun setAccent(ctx: Context, v: Int) {
        accent = v; sp(ctx).edit().putInt("accent", v).apply()
    }

    /** Call in Activity.onCreate before super.onCreate. */
    fun styleActivity(a: android.app.Activity) {
        a.theme.applyStyle(ACCENTS[accent].second, true)
        if (theme == 3) a.theme.applyStyle(R.style.Overlay_Black, true)
    }

    fun isWatched(ctx: Context, key: String): Boolean = sp(ctx).getBoolean("w:$key", false)

    fun setWatched(ctx: Context, key: String, v: Boolean) {
        val e = sp(ctx).edit()
        if (v) e.putBoolean("w:$key", true) else e.remove("w:$key").remove("p:$key").remove("l:$key")
        e.apply()
    }

    fun setTheme(ctx: Context, v: Int) {
        theme = v; sp(ctx).edit().putInt("theme", v).apply()
        applyTheme()
    }

    fun init(ctx: Context) {
        hwDefault = sp(ctx).getBoolean("hw", true)
        sort = sp(ctx).getInt("sort", 0)
        viewMode = sp(ctx).getInt("viewMode", 0).coerceIn(0, 2)
        folderMode = sp(ctx).getInt("folderMode", 0).coerceIn(0, 1)
        theme = sp(ctx).getInt("theme", 0)
        accent = sp(ctx).getInt("accent", 0).coerceIn(0, ACCENTS.size - 1)
        val s = sp(ctx)
        seekStep = s.getInt("seekStep", 10)
        hold2x = s.getBoolean("hold2x", true)
        haptics = s.getBoolean("haptics", true)
        subSize = s.getInt("subSize", 1).coerceIn(0, SUB_SIZES.size - 1)
        subColor = s.getInt("subColor", 0).coerceIn(0, SUB_COLORS.size - 1)
        subBg = s.getBoolean("subBg", false)
        hideDelay = s.getInt("hideDelay", 1).coerceIn(0, HIDE_DELAYS.size - 1)
        repeatMode = s.getInt("repeatMode", 0).coerceIn(0, 3)
    }

    // ---- player settings ----
    var seekStep = 10          // seconds per double-tap
    var hold2x = true          // press and hold for 2x speed
    var haptics = true         // vibrate on gestures
    var subSize = 1            // index into SUB_SIZES
    var subColor = 0           // index into SUB_COLORS
    var subBg = false          // dark box behind subtitles
    var hideDelay = 1          // index into HIDE_DELAYS
    var repeatMode = 0         // 0 off, 1 one, 2 folder, 3 shuffle

    val SEEK_STEPS = intArrayOf(5, 10, 15, 20, 30)
    val SUB_SIZES = arrayOf("Small" to 20, "Normal" to 16, "Large" to 12, "Extra large" to 9, "Huge" to 6)
    val SUB_COLORS = arrayOf("White" to 0xFFFFFF, "Yellow" to 0xFFE000, "Cyan" to 0x00E5FF, "Green" to 0x7CFC00)
    val HIDE_DELAYS = arrayOf("2.5 seconds" to 2500L, "4 seconds" to 4000L, "7 seconds" to 7000L, "Never" to 0L)

    fun saveSettings(ctx: Context) {
        sp(ctx).edit()
            .putInt("seekStep", seekStep).putBoolean("hold2x", hold2x).putBoolean("haptics", haptics)
            .putInt("subSize", subSize).putInt("subColor", subColor).putBoolean("subBg", subBg)
            .putInt("hideDelay", hideDelay).putInt("repeatMode", repeatMode)
            .apply()
    }

    fun setHw(ctx: Context, v: Boolean) {
        hwDefault = v; sp(ctx).edit().putBoolean("hw", v).apply()
    }

    fun setFolderMode(ctx: Context, v: Int) {
        folderMode = v; sp(ctx).edit().putInt("folderMode", v).apply()
    }

    fun setViewMode(ctx: Context, v: Int) {
        viewMode = v; sp(ctx).edit().putInt("viewMode", v).apply()
    }

    fun setSort(ctx: Context, v: Int) {
        sort = v; sp(ctx).edit().putInt("sort", v).apply()
    }
}

fun fmtTime(ms: Long): String {
    val t = (if (ms < 0) 0 else ms) / 1000
    val h = t / 3600
    val m = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun fmtSize(b: Long): String = when {
    b >= 1L shl 30 -> "%.2f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
    else -> "%d KB".format(b / 1024)
}
