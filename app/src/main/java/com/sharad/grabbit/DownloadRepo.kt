package com.sharad.grabbit

import android.content.Context
import android.net.Uri
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class JobState { QUEUED, RUNNING, SAVING, DONE, FAILED, CANCELLED }

data class DlJob(
    val id: String,
    val seq: Int,
    val url: String,
    val options: DlOptions,
    val title: String,
    val state: JobState = JobState.QUEUED,
    val progress: Int = -1,
    val detail: String = "Waiting in queue…",
    val savedUri: Uri? = null,
    val savedMime: String? = null,
    val isConvert: Boolean = false,
) {
    val active get() = state == JobState.QUEUED || state == JobState.RUNNING || state == JobState.SAVING
}

/** The download queue. Runs up to [MAX_PARALLEL] downloads at a time. */
object DownloadRepo {
    const val MAX_PARALLEL = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(MAX_PARALLEL)
    private val seqGen = AtomicInteger(0)
    private val running = ConcurrentHashMap<String, Job>()
    private val cancelled: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lastNotified = ConcurrentHashMap<String, Long>()

    private val _jobs = MutableStateFlow<List<DlJob>>(emptyList())
    val jobs: StateFlow<List<DlJob>> = _jobs.asStateFlow()

    fun get(id: String): DlJob? = _jobs.value.firstOrNull { it.id == id }

    private fun set(id: String, change: (DlJob) -> DlJob) {
        _jobs.update { list -> list.map { if (it.id == id) change(it) else it } }
    }

    fun enqueue(context: Context, urls: List<String>, options: DlOptions): Int {
        val app = context.applicationContext
        val existing = _jobs.value.filter { it.active }.map { it.url }.toSet()
        val fresh = urls.distinct().filter { it !in existing }.map {
            DlJob(UUID.randomUUID().toString(), seqGen.incrementAndGet(), it, options, hostLabel(it))
        }
        if (fresh.isEmpty()) return 0
        _jobs.update { fresh.reversed() + it }
        DownloadService.start(app)
        fresh.forEach { start(app, it.id) }
        return fresh.size
    }

    /** Queue a local video (content:// uri) for conversion to audio. */
    fun enqueueConvert(context: Context, uri: Uri, name: String, options: DlOptions) {
        val app = context.applicationContext
        val job = DlJob(
            UUID.randomUUID().toString(), seqGen.incrementAndGet(), uri.toString(), options,
            name, isConvert = true, detail = "Waiting in queue…",
        )
        _jobs.update { listOf(job) + it }
        DownloadService.start(app)
        start(app, job.id)
    }

    private fun start(app: Context, id: String) {
        cancelled.remove(id)
        running[id] = scope.launch { gate.withPermit { run(app, id) } }
    }

    fun cancel(context: Context, id: String) {
        val job = get(id) ?: return
        if (!job.active) return
        cancelled.add(id)
        try { YoutubeDL.getInstance().destroyProcessById(id) } catch (_: Exception) {}
        running.remove(id)?.cancel()
        set(id) { it.copy(state = JobState.CANCELLED, progress = -1, detail = "Cancelled") }
        Notifier.clearProgress(context.applicationContext, job)
    }

    fun retry(context: Context, id: String) {
        val app = context.applicationContext
        val job = get(id) ?: return
        if (job.active) return
        Notifier.clearResult(app, job)
        set(id) { it.copy(state = JobState.QUEUED, progress = -1, detail = "Waiting in queue…", savedUri = null) }
        DownloadService.start(app)
        start(app, id)
    }

    fun remove(context: Context, id: String) {
        val job = get(id) ?: return
        if (job.active) return
        Notifier.clearResult(context.applicationContext, job)
        _jobs.update { list -> list.filterNot { it.id == id } }
    }

    fun clearFinished() {
        _jobs.update { list -> list.filter { it.active } }
    }

    private fun run(app: Context, id: String) {
        if (id in cancelled) return
        val job = get(id) ?: return
        set(id) { it.copy(state = JobState.RUNNING, detail = "Fetching link…") }
        get(id)?.let { Notifier.progress(app, it) }
        val stamp = System.nanoTime()
        val workDir = File(app.cacheDir, "dl/$id-$stamp").apply { mkdirs() }
        val inputDir = File(app.cacheDir, "convert/$id-$stamp")
        try {
            Engine.ensureInit(app)
            if (job.isConvert && job.options.autoBitrate && job.options.bitrateKbps == null) {
                val info = try { AudioProbe.probe(app, Uri.parse(job.url)) } catch (e: Exception) { null }
                val kbps = AudioProbe.bestBitrate(job.options.audioFormat, info)
                set(id) { it.copy(options = it.options.copy(bitrateKbps = kbps)) }
            }
            val current = get(id) ?: return
            val source = if (job.isConvert) {
                set(id) { it.copy(detail = "Reading video…") }
                Uri.fromFile(copyInput(app, job, inputDir)).toString()
            } else job.url
            if (id in cancelled) throw InterruptedException()
            val req = buildRequest(app, current, source, workDir)
            YoutubeDL.getInstance().execute(req, id, false) { progress, eta, line ->
                onOutput(app, id, progress, eta, line)
            }
            if (id in cancelled) throw InterruptedException()

            set(id) { it.copy(state = JobState.SAVING, progress = -1, detail = "Saving…") }
            get(id)?.let { Notifier.progress(app, it) }
            val files = workDir.walkTopDown()
                .filter { f -> f.isFile && listOf(".part", ".ytdl", ".temp").none { f.name.endsWith(it) } }
                .sortedBy { it.name }
                .toList()
            if (files.isEmpty()) error("Nothing was downloaded")
            val saved = files.map { Saver.publish(app, it) }
            val places = saved.map { it.place }.distinct().joinToString()
            set(id) {
                it.copy(
                    state = JobState.DONE,
                    progress = 100,
                    title = if (it.title == hostLabel(it.url)) cleanName(files.first().name) else it.title,
                    detail = "Saved to $places" + if (files.size > 1) " · ${files.size} files" else "",
                    savedUri = saved.first().uri,
                    savedMime = saved.first().mime,
                )
            }
            get(id)?.let { Notifier.done(app, it) }
        } catch (e: Throwable) {
            if (id in cancelled) {
                set(id) { it.copy(state = JobState.CANCELLED, progress = -1, detail = "Cancelled") }
                get(id)?.let { Notifier.clearProgress(app, it) }
            } else {
                set(id) { it.copy(state = JobState.FAILED, progress = -1, detail = friendlyError(e)) }
                get(id)?.let { Notifier.failed(app, it) }
            }
        } finally {
            workDir.deleteRecursively()
            inputDir.deleteRecursively()
            running.remove(id)
            lastNotified.remove(id)
        }
    }

    private fun onOutput(app: Context, id: String, progress: Float, eta: Long, line: String) {
        if (id in cancelled) return
        val title = if (get(id)?.isConvert == true) null else parseTitle(line)
        val phase = phaseOf(line)
        set(id) { j ->
            val detail = when {
                progress >= 0 && phase == null ->
                    "${progress.toInt()}%" + if (eta > 0) " · ${formatEta(eta)} left" else ""
                phase != null -> phase
                else -> j.detail
            }
            j.copy(
                title = title ?: j.title,
                progress = if (progress >= 0 && phase == null) progress.toInt() else if (phase != null) -1 else j.progress,
                detail = detail,
            )
        }
        val now = System.currentTimeMillis()
        if (now - (lastNotified[id] ?: 0L) > 800) {
            lastNotified[id] = now
            get(id)?.let { Notifier.progress(app, it) }
        }
    }

    private fun copyInput(app: Context, job: DlJob, dir: File): File {
        dir.mkdirs()
        val ext = job.title.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..4 } ?: "mp4"
        val out = File(dir, "input.$ext")
        app.contentResolver.openInputStream(Uri.parse(job.url))?.use { input ->
            out.outputStream().use { input.copyTo(it, 1 shl 20) }
        } ?: error("Could not open the video file")
        return out
    }

    private fun buildConvertRequest(job: DlJob, source: String, workDir: File): YoutubeDLRequest {
        val o = job.options
        val base = job.title.substringBeforeLast('.').ifBlank { "audio" }
            .replace(Regex("""[/\\:*?"<>|]"""), "_").replace("%", "%%").take(100)
        val req = YoutubeDLRequest(source)
        req.addOption("--enable-file-urls")
        req.addOption("-P", workDir.absolutePath)
        req.addOption("-o", "$base.%(ext)s")
        req.addOption("--newline")
        req.addOption("--no-mtime")
        req.addOption("-x")
        req.addOption("--audio-format", o.audioFormat)
        o.bitrateKbps?.let { req.addOption("--audio-quality", "${it}K") }
        return req
    }

    private fun buildRequest(app: Context, job: DlJob, source: String, workDir: File): YoutubeDLRequest {
        if (job.isConvert) return buildConvertRequest(job, source, workDir)
        val o = job.options
        val req = YoutubeDLRequest(source)
        req.addOption("-P", workDir.absolutePath)
        req.addOption("-o", "%(title).80B [%(id)s].%(ext)s")
        req.addOption("--no-mtime")
        req.addOption("--newline")
        req.addOption(if (o.playlist) "--yes-playlist" else "--no-playlist")
        val cookies = Engine.cookieFile(app)
        if (cookies.exists()) req.addOption("--cookies", cookies.absolutePath)

        when (o.mode) {
            Mode.AUDIO -> {
                // Best audio stream available (highest bitrate first)
                req.addOption("-f", "ba/b")
                req.addOption("-S", "abr,asr")
                req.addOption("-x")
                req.addOption("--audio-format", o.audioFormat)
                if (o.audioFormat in listOf("mp3", "m4a", "opus")) req.addOption("--audio-quality", "0")
                req.addOption("--embed-metadata")
                if (o.audioFormat == "mp3") req.addOption("--embed-thumbnail")
            }
            Mode.VIDEO -> {
                val h = o.maxHeight?.let { "[height<=$it]" } ?: ""
                req.addOption("-f", "bv*$h[ext=mp4]+ba[ext=m4a]/b$h[ext=mp4]/bv*$h+ba/b$h/b")
                req.addOption("--merge-output-format", "mp4")
                req.addOption("--embed-metadata")
                if (o.subtitles) {
                    req.addOption("--embed-subs")
                    req.addOption("--sub-langs", "en.*")
                }
            }
        }
        return req
    }

    // ---------- helpers ----------

    private val destRegex = Regex("""(?:Destination: |Merging formats into ")(.+?)"?\s*$""")

    private fun parseTitle(line: String): String? {
        val m = destRegex.find(line) ?: return null
        return cleanName(File(m.groupValues[1]).name).takeIf { it.isNotBlank() }
    }

    private fun cleanName(name: String): String =
        name.replace(Regex("""(\.f[\w-]+)?\.\w+$"""), "")
            .replace(Regex("""\s*\[[^\]]+]$"""), "")
            .trim()

    private fun phaseOf(line: String): String? = when {
        line.startsWith("[Merger]") -> "Merging video and audio…"
        line.startsWith("[ExtractAudio]") -> "Converting to audio…"
        line.startsWith("[EmbedSubtitle]") -> "Adding subtitles…"
        line.startsWith("[EmbedThumbnail]") || line.startsWith("[Metadata]") -> "Finishing…"
        line.contains("Downloading playlist") -> "Reading playlist…"
        else -> null
    }

    private fun formatEta(s: Long): String =
        if (s >= 3600) "${s / 3600}h ${(s % 3600) / 60}m" else if (s >= 60) "${s / 60}m ${s % 60}s" else "${s}s"

    fun hostLabel(url: String): String =
        try { Uri.parse(url).host?.removePrefix("www.")?.removePrefix("m.") ?: url } catch (e: Exception) { url }

    private fun friendlyError(e: Throwable): String {
        val raw = e.message.orEmpty()
        val errLine = raw.lines().lastOrNull { it.contains("ERROR") }?.substringAfter("ERROR:")?.trim()
        val hint = when {
            raw.contains("Sign in to confirm", true) -> " — tap Update yt-dlp, or import YouTube cookies."
            raw.contains("login", true) || raw.contains("cookies", true) || raw.contains("rate-limit", true) ->
                " — this site wants you logged in. Import a cookies.txt file."
            raw.contains("Unsupported URL", true) -> " — this link isn't supported."
            else -> " — try Update yt-dlp; sites change often."
        }
        return "Failed: " + (errLine ?: raw.take(200)).take(220) + hint
    }
}
