package com.sharad.grabbit

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Owns the yt-dlp + FFmpeg engine: first-run unpacking, version and updates. */
object Engine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow("Preparing download engine… (first launch takes a few seconds)")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _updating = MutableStateFlow(false)
    val updating: StateFlow<Boolean> = _updating.asStateFlow()

    @Volatile
    private var ready = false

    @Synchronized
    fun ensureInit(context: Context) {
        if (ready) return
        val app = context.applicationContext
        YoutubeDL.getInstance().init(app)
        FFmpeg.getInstance().init(app)
        ready = true
        _status.value = "Ready · yt-dlp ${version(app)}"
    }

    fun startInit(context: Context) {
        val app = context.applicationContext
        scope.launch {
            try {
                ensureInit(app)
            } catch (e: Exception) {
                _status.value = "Engine failed to start: ${e.message}"
            }
        }
    }

    fun update(context: Context) {
        if (_updating.value) return
        val app = context.applicationContext
        _updating.value = true
        _status.value = "Updating yt-dlp…"
        scope.launch {
            _status.value = try {
                ensureInit(app)
                val r = YoutubeDL.getInstance().updateYoutubeDL(app)
                val v = version(app)
                if (r.toString().contains("ALREADY", true)) "Already up to date · yt-dlp $v"
                else "Updated · yt-dlp $v"
            } catch (e: Exception) {
                "Update failed: ${e.message}"
            }
            _updating.value = false
        }
    }

    private fun version(app: Context): String =
        try { YoutubeDL.getInstance().version(app) ?: "unknown" } catch (e: Exception) { "unknown" }

    fun cookieFile(context: Context) = File(context.applicationContext.filesDir, "cookies.txt")
}
