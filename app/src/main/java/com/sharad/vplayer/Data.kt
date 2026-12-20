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

    /** 0 = follow system, 1 = light, 2 = dark */
    var theme: Int = 0

    fun applyTheme() {
        AppCompatDelegate.setDefaultNightMode(
            when (theme) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    fun setTheme(ctx: Context, v: Int) {
        theme = v; sp(ctx).edit().putInt("theme", v).apply()
        applyTheme()
    }

    fun init(ctx: Context) {
        hwDefault = sp(ctx).getBoolean("hw", true)
        sort = sp(ctx).getInt("sort", 0)
        theme = sp(ctx).getInt("theme", 0)
    }

    fun setHw(ctx: Context, v: Boolean) {
        hwDefault = v; sp(ctx).edit().putBoolean("hw", v).apply()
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
