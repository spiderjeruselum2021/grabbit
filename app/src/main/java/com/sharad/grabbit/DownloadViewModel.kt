package com.sharad.grabbit

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

enum class Mode { VIDEO, AUDIO }

data class UiState(
    val ready: Boolean = false,
    val busy: Boolean = false,
    val progress: Int = -1,
    val engine: String = "Preparing download engine… (first launch takes a few seconds)",
    val status: String = "",
    val log: String = "",
    val hasCookies: Boolean = false,
)

class DownloadViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var job: Job? = null
    private var processId: String? = null
    private val logLines = ArrayDeque<String>()

    private val cookieFile get() = File(getApplication<Application>().filesDir, "cookies.txt")

    init {
        _state.update { it.copy(hasCookies = cookieFile.exists()) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                Engine.ensureInit(getApplication())
                val v = YoutubeDL.getInstance().version(getApplication())
                _state.update { it.copy(ready = true, engine = "Ready · yt-dlp ${v ?: "unknown"}") }
            } catch (e: Exception) {
                _state.update { it.copy(engine = "Engine failed to start: ${e.message}") }
            }
        }
    }

    fun download(url: String, mode: Mode, maxHeight: Int?) {
        val s = _state.value
        if (s.busy || !s.ready) return
        val ctx = getApplication<Application>()
        val id = UUID.randomUUID().toString()
        processId = id
        logLines.clear()
        _state.update { it.copy(busy = true, progress = -1, status = "Fetching link…", log = "") }

        job = viewModelScope.launch(Dispatchers.IO) {
            val workDir = File(ctx.cacheDir, "dl/$id").apply { mkdirs() }
            try {
                val req = YoutubeDLRequest(url.trim())
                req.addOption("-P", workDir.absolutePath)
                req.addOption("-o", "%(title).80B [%(id)s].%(ext)s")
                req.addOption("--no-mtime")
                req.addOption("--no-playlist")
                req.addOption("--newline")
                if (cookieFile.exists()) req.addOption("--cookies", cookieFile.absolutePath)

                when (mode) {
                    Mode.AUDIO -> {
                        req.addOption("-f", "ba/b")
                        req.addOption("-x")
                        req.addOption("--audio-format", "mp3")
                        req.addOption("--audio-quality", "0")
                    }
                    Mode.VIDEO -> {
                        val h = if (maxHeight != null) "[height<=$maxHeight]" else ""
                        req.addOption(
                            "-f",
                            "bv*$h[ext=mp4]+ba[ext=m4a]/b$h[ext=mp4]/bv*$h+ba/b$h/b"
                        )
                        req.addOption("--merge-output-format", "mp4")
                    }
                }

                YoutubeDL.getInstance().execute(req, id, false) { progress, eta, line ->
                    addLog(line)
                    val text = if (progress >= 0) {
                        "Downloading ${progress.toInt()}%" + if (eta > 0) " · ${eta}s left" else ""
                    } else "Working…"
                    _state.update { it.copy(progress = progress.toInt(), status = text, log = logText()) }
                }

                _state.update { it.copy(progress = -1, status = "Saving…") }
                val files = workDir.listFiles()
                    ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                    .orEmpty()
                if (files.isEmpty()) error("Nothing was downloaded")
                val places = files.map { Saver.publish(ctx, it) }.toSet()
                _state.update {
                    it.copy(
                        busy = false, progress = 100,
                        status = "✓ Saved ${files.size} file${if (files.size > 1) "s" else ""} to ${places.joinToString()}",
                    )
                }
            } catch (e: Throwable) {
                val cancelled = job?.isCancelled == true || processId == null
                val msg = if (cancelled) "Cancelled" else friendlyError(e)
                _state.update { it.copy(busy = false, progress = -1, status = msg, log = logText()) }
            } finally {
                workDir.deleteRecursively()
                processId = null
            }
        }
    }

    fun cancel() {
        processId?.let { YoutubeDL.getInstance().destroyProcessById(it) }
        processId = null
    }

    fun updateEngine() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, progress = -1, status = "Updating yt-dlp…") }
        viewModelScope.launch(Dispatchers.IO) {
            val msg = try {
                Engine.ensureInit(getApplication())
                val r = YoutubeDL.getInstance().updateYoutubeDL(getApplication())
                val v = YoutubeDL.getInstance().version(getApplication())
                _state.update { it.copy(ready = true, engine = "Ready · yt-dlp ${v ?: "unknown"}") }
                "Update result: ${r?.toString() ?: "done"}"
            } catch (e: Exception) {
                "Update failed: ${e.message}"
            }
            _state.update { it.copy(busy = false, status = msg) }
        }
    }

    fun importCookies(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val msg = try {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                    cookieFile.outputStream().use { input.copyTo(it) }
                }
                "Cookies imported — used for every download"
            } catch (e: Exception) {
                "Could not import cookies: ${e.message}"
            }
            _state.update { it.copy(status = msg, hasCookies = cookieFile.exists()) }
        }
    }

    fun removeCookies() {
        cookieFile.delete()
        _state.update { it.copy(status = "Cookies removed", hasCookies = false) }
    }

    private fun addLog(line: String) {
        if (line.isBlank()) return
        synchronized(logLines) {
            logLines.addLast(line.trim())
            while (logLines.size > 8) logLines.removeFirst()
        }
    }

    private fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }

    private fun friendlyError(e: Throwable): String {
        val raw = e.message.orEmpty()
        val errLine = raw.lines().lastOrNull { it.contains("ERROR") }?.substringAfter("ERROR:")?.trim()
        val hint = when {
            raw.contains("login", true) || raw.contains("cookies", true) || raw.contains("rate-limit", true) ->
                "\nTip: this site wants you logged in. Import a cookies.txt file."
            raw.contains("Unsupported URL", true) -> "\nThis link isn't supported."
            raw.contains("Sign in to confirm", true) ->
                "\nTip: update yt-dlp, or import YouTube cookies."
            else -> "\nTip: try 'Update yt-dlp' — sites change often."
        }
        return "✗ Failed: " + (errLine ?: raw.take(300)) + hint
    }
}
