package com.sharad.vplayer

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Rational
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.sharad.vplayer.databinding.ActivityPlayerBinding
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.io.File
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INDEX = "index"
        const val EXTRA_FROM_LIST = "from_list"
    }

    private lateinit var b: ActivityPlayerBinding
    private var libVLC: LibVLC? = null
    private var player: MediaPlayer? = null
    private var pfd: ParcelFileDescriptor? = null

    private var items: List<PlayItem> = emptyList()
    private var index = 0
    private var hw = true
    private var speed = 1.0f
    private var abA = -1L
    private var abB = -1L
    private var holding2x = false
    private var sleepAtEnd = false
    private var sleepUntil = 0L
    private val sleepRunnable = Runnable {
        pause(); sleepUntil = 0L; toast("Sleep timer: paused")
    }
    private var resumeAt = -1L
    private var started = false
    private val extraSubs = HashMap<Int, MutableList<File>>()
    private var pendingSubs = false

    private val handler = Handler(Looper.getMainLooper())
    private var controlsShown = true
    private var locked = false
    private var userSeeking = false
    private var inPip = false

    private lateinit var audio: AudioManager
    private var focusReq: AudioFocusRequest? = null
    private var maxVol = 15

    private data class Scale(val mode: Int, val label: String)
    private val scales = listOf(
        Scale(0, "Fit to screen"),
        Scale(1, "Crop"),
        Scale(2, "Stretch"),
        Scale(3, "16:9"),
        Scale(4, "4:3"),
        Scale(5, "100%"),
    )
    private var scaleIdx = 0

    // 0 = auto (follow video), 1 = landscape, 2 = portrait
    private var rotateMode = 0

    private val hideRunnable = Runnable { if (player?.isPlaying == true) showControls(false) }
    private val hideIndicator = Runnable { b.indicator.visibility = View.GONE }
    private val hideUnlock = Runnable { b.btnUnlock.visibility = View.GONE }

    private val pickSubtitle =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { addSubtitle(it) } }

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
        }
    }

    // ---------------- lifecycle ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.init(this)
        Prefs.styleActivity(this)
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()

        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        Prefs.init(this)
        hw = Prefs.hwDefault

        ViewCompat.setOnApplyWindowInsetsListener(b.controls) { v, insets ->
            val c = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(c.left, c.top, c.right, c.bottom)
            insets
        }

        createVlc()

        b.root.addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or_, ob ->
            if (r - l != or_ - ol || bt - t != ob - ot) b.root.post { applyScale() }
        }
        setupButtons()
        setupGestures()
        readIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        savePosition()
        readIntent(intent)
        if (started) load(index)
    }

    private fun readIntent(i: Intent) {
        val data = i.data
        val fromList = i.getBooleanExtra(EXTRA_FROM_LIST, false)
        if (fromList && Playlist.items.isNotEmpty()) {
            items = Playlist.items
            index = i.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, items.size - 1)
        } else if (data != null) {
            val path = if (data.scheme == "file") data.path else null
            items = listOf(PlayItem(displayName(data), data, path))
            index = 0
        } else {
            finish()
        }
        resumeAt = -1L
    }

    private fun displayName(uri: Uri): String {
        if (uri.scheme == "content") {
            try {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.let { return it }
                }
            } catch (_: Exception) {
            }
        }
        return uri.lastPathSegment ?: uri.toString()
    }

    override fun onStart() {
        super.onStart()
        player?.attachViews(b.videoLayout, null, true, true)
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        if (items.isNotEmpty()) {
            load(index, resumeAt)
            started = true
        }
    }

    override fun onStop() {
        super.onStop()
        val p = player
        if (p != null) {
            resumeAt = p.time.let { if (it > 0) it else -1L }
            savePosition()
            p.stop()
            p.detachViews()
        }
        try {
            unregisterReceiver(noisy)
        } catch (_: Exception) {
        }
        abandonFocus()
        closePfd()
        if (inPip) finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        player?.release()
        libVLC?.release()
        player = null
        libVLC = null
        closePfd()
    }

    // ---------------- playback ----------------

    private fun vlcOptions(): ArrayList<String> {
        val color = Prefs.SUB_COLORS[Prefs.subColor].second
        val o = arrayListOf(
            "--audio-time-stretch",
            "--freetype-rel-fontsize=" + Prefs.SUB_SIZES[Prefs.subSize].second,
            "--freetype-color=$color",
            "--freetype-bold",
            "--freetype-outline-thickness=4",
        )
        if (Prefs.subBg) {
            o += "--freetype-background-opacity=170"
            o += "--freetype-background-color=0"
        } else {
            o += "--freetype-background-opacity=0"
        }
        return o
    }

    private fun createVlc() {
        libVLC = LibVLC(this, vlcOptions())
        player = MediaPlayer(libVLC).also { it.setEventListener(MediaPlayer.EventListener { e -> onVlcEvent(e) }) }
    }

    /** Subtitle style options are set when VLC starts, so restart it in place. */
    private fun restartVlc() {
        val p = player ?: return
        val t = p.time
        savePosition()
        p.stop()
        p.detachViews()
        p.release()
        libVLC?.release()
        closePfd()
        createVlc()
        player?.attachViews(b.videoLayout, null, true, true)
        load(index, if (t > 0) t else -1L)
    }

    private fun closePfd() {
        try {
            pfd?.close()
        } catch (_: Exception) {
        }
        pfd = null
    }

    private fun createMedia(item: PlayItem): Media? {
        val vlc = libVLC ?: return null
        try {
            val path = item.path
            if (path != null) {
                val f = File(path)
                if (f.canRead()) return Media(vlc, Uri.fromFile(f))
            }
            val uri = item.uri
            if (uri.scheme == "content") {
                val fd = contentResolver.openFileDescriptor(uri, "r") ?: return null
                pfd = fd
                return Media(vlc, fd.fileDescriptor)
            }
            return Media(vlc, uri)
        } catch (e: Exception) {
            e.printStackTrace()
            return null
        }
    }

    /** startAt: ms, or -1 to resume from saved position. */
    private fun load(i: Int, startAt: Long = -1L) {
        val p = player ?: return
        if (i !in items.indices) return
        index = i
        val item = items[i]
        p.stop()
        closePfd()
        val media = createMedia(item)
        if (media == null) {
            toast("Can't open this file")
            return
        }
        media.setHWDecoderEnabled(hw, false)
        val pos = if (startAt >= 0) startAt else Prefs.getPos(this, item.key)
        if (pos > 3000) media.addOption(":start-time=" + (pos / 1000.0))
        p.setMedia(media)
        media.release()

        b.title.text = item.name
        Prefs.setWatched(this, item.key, true)
        abA = -1L; abB = -1L
        b.seek.progress = 0
        b.cur.text = fmtTime(0)
        b.btnPrev.alpha = if (i > 0) 1f else 0.35f
        b.btnNext.alpha = if (i < items.size - 1) 1f else 0.35f
        updateHwBadge()
        pendingSubs = extraSubs[i]?.isNotEmpty() == true
        requestFocus()
        p.play()
        p.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT)
        applyScale()
        showControls(true)
        if (pos > 3000 && startAt < 0) indicate("Resumed from ${fmtTime(pos)}")
    }

    private fun onVlcEvent(e: MediaPlayer.Event) {
        val p = player ?: return
        when (e.type) {
            MediaPlayer.Event.Playing -> {
                if (p.rate != speed) p.setRate(speed)
                if (pendingSubs) applySubs()
                applyScale()
                updatePlayIcon()
                scheduleHide()
            }
            MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> updatePlayIcon()
            MediaPlayer.Event.LengthChanged -> {
                b.seek.max = e.lengthChanged.toInt().coerceAtLeast(1)
                b.total.text = fmtTime(e.lengthChanged)
            }
            MediaPlayer.Event.TimeChanged -> {
                if (abA >= 0 && abB > abA && e.timeChanged >= abB) p.setTime(abA)
                if (!userSeeking) {
                    b.seek.progress = e.timeChanged.toInt()
                    b.cur.text = fmtTime(e.timeChanged)
                }
            }
            MediaPlayer.Event.Vout -> if (e.voutCount > 0) { applyRotation(); applyScale() }
            MediaPlayer.Event.EndReached -> handler.post { onEnded() }
            MediaPlayer.Event.EncounteredError -> toast("Playback error")
        }
    }

    private fun onEnded() {
        items.getOrNull(index)?.let { Prefs.clearPos(this, it.key) }
        if (sleepAtEnd) {
            sleepAtEnd = false
            toast("Sleep timer: stopped at end of video")
            finish(); return
        }
        when (Prefs.repeatMode) {
            1 -> load(index, 0)
            2 -> load(if (index < items.size - 1) index + 1 else 0, 0)
            3 -> {
                val next = if (items.size > 1) (items.indices - index).random() else index
                load(next, 0)
            }
            else -> if (index < items.size - 1) load(index + 1, 0) else finish()
        }
    }

    private fun savePosition() {
        val p = player ?: return
        val item = items.getOrNull(index) ?: return
        val len = p.length
        val t = p.time
        if (len <= 0 || t <= 0) return
        if (t > len - 5000) Prefs.clearPos(this, item.key) else Prefs.savePos(this, item.key, t, len)
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) pause() else {
            requestFocus()
            p.play()
        }
        showControls(true)
    }

    private fun pause() {
        player?.pause()
        updatePlayIcon()
    }

    private fun updateRepeatIcon() {
        val m = Prefs.repeatMode
        b.btnRepeat.setImageResource(
            when (m) { 1 -> R.drawable.ic_repeat_one; 3 -> R.drawable.ic_shuffle; else -> R.drawable.ic_repeat }
        )
        b.btnRepeat.alpha = if (m == 0) 0.45f else 1f
        b.btnRepeat.contentDescription =
            "Repeat mode: " + arrayOf("off", "this video", "folder", "shuffle")[m]
    }

    private fun buzz() {
        if (Prefs.haptics) b.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun updateHwBadge() {
        b.btnHw.text = if (hw) "HW" else "SW"
    }

    private fun updatePlayIcon() {
        b.btnPlay.setImageResource(if (player?.isPlaying == true) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun seekTo(ms: Long) {
        val p = player ?: return
        val len = p.length
        val t = if (len > 0) ms.coerceIn(0, len - 500) else ms.coerceAtLeast(0)
        p.setTime(t)
        b.seek.progress = t.toInt()
        b.cur.text = fmtTime(t)
    }

    private fun requestFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusReq = req
        audio.requestAudioFocus(req)
    }

    private fun abandonFocus() {
        focusReq?.let { audio.abandonAudioFocusRequest(it) }
        focusReq = null
    }

    // ---------------- controls ----------------

    private fun setupButtons() {
        b.btnBack.setOnClickListener { finish() }
        b.btnPlay.setOnClickListener { togglePlay() }
        b.btnPrev.setOnClickListener { if (index > 0) { savePosition(); load(index - 1) } }
        b.btnNext.setOnClickListener { if (index < items.size - 1) { savePosition(); load(index + 1) } }
        b.btnLock.setOnClickListener { setLocked(true); buzz() }
        b.btnRepeat.setOnClickListener {
            Prefs.repeatMode = (Prefs.repeatMode + 1) % 4
            Prefs.saveSettings(this)
            updateRepeatIcon()
            indicate(arrayOf("Repeat off", "Repeat this video", "Repeat folder", "Shuffle")[Prefs.repeatMode])
            scheduleHide()
        }
        updateRepeatIcon()
        b.btnUnlock.setOnClickListener { setLocked(false) }
        b.btnAspect.setOnClickListener {
            scaleIdx = (scaleIdx + 1) % scales.size
            applyScale()
            indicate(scales[scaleIdx].label)
            scheduleHide()
        }
        b.btnRotate.setOnClickListener {
            rotateMode = if (isLandscape()) 2 else 1
            applyRotation()
            scheduleHide()
        }
        b.btnHw.setOnClickListener {
            hw = !hw
            val t = player?.time ?: 0L
            load(index, t)
            indicate(if (hw) "HW decoder" else "SW decoder")
        }
        b.btnAudio.setOnClickListener { audioDialog() }
        b.btnSub.setOnClickListener { subtitleDialog() }
        b.btnMore.setOnClickListener { moreMenu(it) }

        b.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) b.cur.text = fmtTime(progress.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                userSeeking = true
                handler.removeCallbacks(hideRunnable)
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                seekTo(sb.progress.toLong())
                scheduleHide()
            }
        })
    }

    private fun showControls(show: Boolean) {
        controlsShown = show
        if (locked || inPip) {
            b.controls.visibility = View.GONE
            return
        }
        b.controls.animate().cancel()
        if (show) {
            b.controls.visibility = View.VISIBLE
            b.controls.alpha = 1f
            scheduleHide()
        } else {
            b.controls.animate().alpha(0f).setDuration(200).withEndAction {
                b.controls.visibility = View.GONE
            }.start()
            hideSystemUi()
        }
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        val delay = Prefs.HIDE_DELAYS[Prefs.hideDelay].second
        val a11y = (getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager).isTouchExplorationEnabled
        if (controlsShown && delay > 0 && !a11y) handler.postDelayed(hideRunnable, delay)
    }

    private fun setLocked(l: Boolean) {
        locked = l
        if (l) {
            b.controls.visibility = View.GONE
            flashUnlock()
        } else {
            b.btnUnlock.visibility = View.GONE
            showControls(true)
        }
    }

    private fun flashUnlock() {
        b.btnUnlock.visibility = View.VISIBLE
        handler.removeCallbacks(hideUnlock)
        handler.postDelayed(hideUnlock, 2500)
    }

    private fun indicate(text: String) {
        b.indicator.text = text
        b.indicator.visibility = View.VISIBLE
        handler.removeCallbacks(hideIndicator)
        handler.postDelayed(hideIndicator, 900)
    }

    private fun hideSystemUi() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    /** Display size of the video (after pixel aspect + rotation), or null if unknown yet. */
    private fun videoSize(): Pair<Float, Float>? {
        val vt = try { player?.currentVideoTrack } catch (_: Throwable) { null } ?: return null
        if (vt.width <= 0 || vt.height <= 0) return null
        var w = vt.width.toFloat()
        val h = vt.height.toFloat()
        if (vt.sarNum > 0 && vt.sarDen > 0) w = w * vt.sarNum / vt.sarDen
        return if (vt.orientation in 4..7) Pair(h, w) else Pair(w, h)
    }

    /**
     * VLC always renders "fit to screen"; every other mode is done by scaling the
     * video view around its centre, which works reliably after rotation too.
     */
    private fun applyScale() {
        val v = b.videoLayout
        val lw = b.root.width.toFloat()
        val lh = b.root.height.toFloat()
        val size = videoSize()
        if (lw <= 0 || lh <= 0 || size == null) {
            v.scaleX = 1f; v.scaleY = 1f
            return
        }
        val (vw, vh) = size
        val fit = minOf(lw / vw, lh / vh)
        val fw = vw * fit
        val fh = vh * fit
        fun boxFor(aspect: Float): Pair<Float, Float> =
            if (lw / lh > aspect) Pair(lh * aspect, lh) else Pair(lw, lw / aspect)
        var sx = 1f
        var sy = 1f
        when (scales[scaleIdx].mode) {
            1 -> { val s = maxOf(lw / fw, lh / fh); sx = s; sy = s }
            2 -> { sx = lw / fw; sy = lh / fh }
            3 -> { val (tw, th) = boxFor(16f / 9f); sx = tw / fw; sy = th / fh }
            4 -> { val (tw, th) = boxFor(4f / 3f); sx = tw / fw; sy = th / fh }
            5 -> { val s = vw / fw; sx = s; sy = s }
        }
        v.pivotX = v.width / 2f
        v.pivotY = v.height / 2f
        v.scaleX = sx
        v.scaleY = sy
    }

    private fun isLandscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun applyRotation() {
        requestedOrientation = when (rotateMode) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> {
                val vt = try { player?.currentVideoTrack } catch (_: Throwable) { null }
                if (vt != null && vt.width > 0 && vt.height > 0) {
                    val rotated = vt.orientation in 4..7
                    val w = if (rotated) vt.height else vt.width
                    val h = if (rotated) vt.width else vt.height
                    if (h > w) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
    }

    // ---------------- dialogs ----------------

    private fun audioDialog() {
        val p = player ?: return
        val tracks = p.audioTracks
        if (tracks.isNullOrEmpty()) {
            toast("No audio tracks"); return
        }
        val names = tracks.map { it.name ?: "Track ${it.id}" }.toTypedArray()
        val cur = tracks.indexOfFirst { it.id == p.audioTrack }
        AlertDialog.Builder(this).setTitle("Audio track")
            .setSingleChoiceItems(names, cur) { d, w ->
                p.setAudioTrack(tracks[w].id); d.dismiss()
            }.show()
    }

    private fun subtitleDialog() {
        val p = player ?: return
        val tracks = p.spuTracks ?: emptyArray()
        val names = tracks.map { it.name ?: "Track ${it.id}" }.toMutableList()
        names += "Open subtitle file…"
        names += "Subtitle sync…"
        val cur = tracks.indexOfFirst { it.id == p.spuTrack }
        AlertDialog.Builder(this).setTitle("Subtitles")
            .setSingleChoiceItems(names.toTypedArray(), cur) { d, w ->
                d.dismiss()
                when {
                    w < tracks.size -> p.setSpuTrack(tracks[w].id)
                    w == tracks.size -> pickSubtitle.launch(arrayOf("*/*"))
                    else -> syncDialog()
                }
            }.show()
    }

    private fun addSubtitle(uri: Uri) {
        try {
            val name = displayName(uri).replace("/", "_")
            val f = File(cacheDir, name)
            contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
            extraSubs.getOrPut(index) { mutableListOf() }.add(f)
            val p = player
            if (p != null && p.isPlaying) p.addSlave(0, Uri.fromFile(f), true) else pendingSubs = true
            toast("Subtitle loaded")
        } catch (e: Exception) {
            toast("Couldn't load subtitle")
        }
    }

    private fun applySubs() {
        pendingSubs = false
        val p = player ?: return
        extraSubs[index]?.forEach { p.addSlave(0, Uri.fromFile(it), true) }
    }

    @SuppressLint("SetTextI18n")
    private fun syncDialog() {
        val p = player ?: return
        val label = TextView(this).apply {
            textSize = 22f; gravity = Gravity.CENTER; setPadding(0, 24, 0, 24)
        }
        fun refresh() { label.text = "%+.1f s".format(p.spuDelay / 1_000_000.0) }
        refresh()
        fun step(d: Long) { p.setSpuDelay(p.spuDelay + d); refresh() }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(Button(context).apply { text = "−0.5s"; setOnClickListener { step(-500_000) } })
            addView(Button(context).apply { text = "+0.5s"; setOnClickListener { step(500_000) } })
            addView(Button(context).apply { text = "Reset"; setOnClickListener { p.setSpuDelay(0); refresh() } })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(32, 16, 32, 0)
            addView(label); addView(row)
        }
        AlertDialog.Builder(this).setTitle("Subtitle delay").setView(box)
            .setPositiveButton("Done", null).show()
    }

    private fun moreMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Playback speed (${speed}x)")
        m.menu.add(0, 2, 0, when {
            abA < 0 -> "A-B repeat: set start (A)"
            abB < 0 -> "A-B repeat: set end (B)"
            else -> "A-B repeat: clear"
        })
        m.menu.add(0, 5, 0, if (sleepUntil > 0 || sleepAtEnd) "Sleep timer (on)" else "Sleep timer")
        m.menu.add(0, 6, 0, "Player settings")
        m.menu.add(0, 3, 0, "Picture-in-picture")
        m.menu.add(0, 4, 0, "Video scale: ${scales[scaleIdx].label}")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> speedDialog()
                2 -> abRepeat()
                5 -> sleepDialog()
                6 -> settingsDialog()
                3 -> enterPip()
                4 -> {
                    AlertDialog.Builder(this).setTitle("Video scale")
                        .setSingleChoiceItems(scales.map { s -> s.label }.toTypedArray(), scaleIdx) { d, w ->
                            scaleIdx = w; applyScale(); indicate(scales[w].label); d.dismiss()
                        }.show()
                }
            }
            true
        }
        m.show()
        handler.removeCallbacks(hideRunnable)
    }

    private fun abRepeat() {
        val t = player?.time ?: return
        when {
            abA < 0 -> { abA = t; indicate("A set at ${fmtTime(t)}") }
            abB < 0 -> {
                if (t <= abA + 500) { toast("B must be after A"); return }
                abB = t; player?.setTime(abA); indicate("Looping ${fmtTime(abA)} – ${fmtTime(abB)}")
            }
            else -> { abA = -1L; abB = -1L; indicate("A-B repeat off") }
        }
    }

    private fun sleepDialog() {
        val opts = arrayOf("Off", "15 minutes", "30 minutes", "45 minutes", "1 hour", "1.5 hours", "End of this video")
        val mins = intArrayOf(0, 15, 30, 45, 60, 90)
        AlertDialog.Builder(this).setTitle("Sleep timer")
            .setItems(opts) { _, w ->
                handler.removeCallbacks(sleepRunnable)
                sleepUntil = 0L; sleepAtEnd = false
                when {
                    w == 0 -> indicate("Sleep timer off")
                    w == opts.size - 1 -> { sleepAtEnd = true; indicate("Stops at end of video") }
                    else -> {
                        val ms = mins[w] * 60_000L
                        sleepUntil = System.currentTimeMillis() + ms
                        handler.postDelayed(sleepRunnable, ms)
                        indicate("Pausing in ${opts[w]}")
                    }
                }
            }.show()
    }

    private fun settingsDialog() {
        val subtitleRestart = { restartVlc() }
        val items = arrayOf(
            "Double-tap skip: ${Prefs.seekStep} s",
            "Hold for 2x speed: " + if (Prefs.hold2x) "on" else "off",
            "Subtitle size: " + Prefs.SUB_SIZES[Prefs.subSize].first,
            "Subtitle colour: " + Prefs.SUB_COLORS[Prefs.subColor].first,
            "Subtitle background box: " + if (Prefs.subBg) "on" else "off",
            "Hide controls after: " + Prefs.HIDE_DELAYS[Prefs.hideDelay].first,
            "Vibrate on gestures: " + if (Prefs.haptics) "on" else "off",
        )
        fun pick(title: String, names: Array<String>, cur: Int, set: (Int) -> Unit) {
            AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(names, cur) { d, w -> d.dismiss(); set(w); Prefs.saveSettings(this); settingsDialog() }
                .show()
        }
        AlertDialog.Builder(this).setTitle("Player settings")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> pick("Double-tap skip", Prefs.SEEK_STEPS.map { "$it seconds" }.toTypedArray(),
                        Prefs.SEEK_STEPS.indexOf(Prefs.seekStep)) { Prefs.seekStep = Prefs.SEEK_STEPS[it] }
                    1 -> { Prefs.hold2x = !Prefs.hold2x; Prefs.saveSettings(this); settingsDialog() }
                    2 -> pick("Subtitle size", Prefs.SUB_SIZES.map { it.first }.toTypedArray(), Prefs.subSize) {
                        Prefs.subSize = it; subtitleRestart()
                    }
                    3 -> pick("Subtitle colour", Prefs.SUB_COLORS.map { it.first }.toTypedArray(), Prefs.subColor) {
                        Prefs.subColor = it; subtitleRestart()
                    }
                    4 -> { Prefs.subBg = !Prefs.subBg; Prefs.saveSettings(this); subtitleRestart(); settingsDialog() }
                    5 -> pick("Hide controls after", Prefs.HIDE_DELAYS.map { it.first }.toTypedArray(), Prefs.hideDelay) {
                        Prefs.hideDelay = it; scheduleHide()
                    }
                    6 -> { Prefs.haptics = !Prefs.haptics; Prefs.saveSettings(this); settingsDialog() }
                }
            }
            .setPositiveButton("Close", null)
            .show()
    }

    private fun speedDialog() {
        val speeds = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 3.0f)
        val cur = speeds.indexOfFirst { it == speed }
        AlertDialog.Builder(this).setTitle("Playback speed")
            .setSingleChoiceItems(speeds.map { "${it}x" }.toTypedArray(), cur) { d, w ->
                speed = speeds[w]; player?.setRate(speed); indicate("${speed}x"); d.dismiss()
            }.show()
    }

    private fun enterPip() {
        val vt = try { player?.currentVideoTrack } catch (_: Throwable) { null }
        var w = vt?.width ?: 16
        var h = vt?.height ?: 9
        if (vt != null && vt.orientation in 4..7) { val t = w; w = h; h = t }
        if (w <= 0 || h <= 0) { w = 16; h = 9 }
        val r = (w.toFloat() / h).coerceIn(0.42f, 2.38f)
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((r * 1000).toInt(), 1000))
            .build()
        try {
            enterPictureInPictureMode(params)
        } catch (e: Exception) {
            toast("Picture-in-picture not available")
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (inPip) {
            b.controls.visibility = View.GONE
            b.indicator.visibility = View.GONE
        } else showControls(true)
    }

    // ---------------- gestures ----------------

    private enum class Mode { NONE, SEEK, BRIGHT, VOLUME }

    private var mode = Mode.NONE
    private var startTime = 0L
    private var seekTarget = 0L
    private var startBright = 0.5f
    private var startVolLevel = 0f
    private var pinchScale = 1f

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val density = resources.displayMetrics.density
        val edge = 48 * density

        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                // Extra taps on the same side keep skipping (tap-tap-tap = 30 s), like MX.
                if (!locked && System.currentTimeMillis() < seekWindowUntil && sideOf(e.x) == seekSide) {
                    seekStep(e)
                }
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (System.currentTimeMillis() < seekWindowUntil) return true
                if (locked) flashUnlock() else showControls(!controlsShown)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val side = sideOf(e.x)
                if (side == 0) {
                    togglePlay(); buzz()
                } else {
                    if (System.currentTimeMillis() >= seekWindowUntil || side != seekSide) seekAccum = 0
                    seekStep(e)
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val p = player ?: return
                if (locked || !Prefs.hold2x || !p.isPlaying || pinching || mode != Mode.NONE) return
                holding2x = true
                p.setRate(speed * 2f)
                b.speedBadge.text = "${speed * 2f}x  ▶▶"
                b.speedBadge.visibility = View.VISIBLE
                buzz()
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || e1 == null || e2.pointerCount > 1 || pinching) return false
                if (e1.y < edge || e1.y > b.touch.height - edge) return false
                val p = player ?: return false
                val totalX = e2.x - e1.x
                val totalY = e2.y - e1.y
                if (mode == Mode.NONE) {
                    if (abs(totalX) < 12 * density && abs(totalY) < 12 * density) return false
                    mode = when {
                        abs(totalX) > abs(totalY) -> Mode.SEEK
                        e1.x < b.touch.width / 2f -> Mode.BRIGHT
                        else -> Mode.VOLUME
                    }
                    startTime = p.time
                    startBright = window.attributes.screenBrightness.let { if (it < 0) currentSystemBrightness() else it }
                    startVolLevel = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() +
                        if (p.volume > 100) (p.volume - 100) / 100f * maxVol else 0f
                }
                when (mode) {
                    Mode.SEEK -> {
                        val len = p.length
                        val delta = (totalX / b.touch.width * 120_000).toLong()
                        seekTarget = (startTime + delta).coerceIn(0, if (len > 0) len else Long.MAX_VALUE)
                        val sign = if (delta >= 0) "+" else "−"
                        b.indicator.text = "${fmtTime(seekTarget)}\n[$sign${fmtTime(abs(delta))}]"
                        b.indicator.visibility = View.VISIBLE
                        handler.removeCallbacks(hideIndicator)
                    }
                    Mode.BRIGHT -> {
                        val v = (startBright - totalY / b.touch.height * 1.3f).coerceIn(0.01f, 1f)
                        val lp = window.attributes
                        lp.screenBrightness = v
                        window.attributes = lp
                        indicate("Brightness ${(v * 100).toInt()}%")
                    }
                    Mode.VOLUME -> {
                        val level = (startVolLevel - totalY / b.touch.height * maxVol * 1.5f)
                            .coerceIn(0f, maxVol * 2f)
                        if (level <= maxVol) {
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, level.toInt(), 0)
                            p.setVolume(100)
                            indicate("Volume ${level.toInt()}")
                        } else {
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)
                            val boost = 100 + ((level - maxVol) / maxVol * 100).toInt()
                            p.setVolume(boost)
                            indicate("Boost $boost%")
                        }
                    }
                    Mode.NONE -> {}
                }
                return true
            }
        })

        val sd = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (locked) return false
                pinching = true; pinchScale = 1f; return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                pinchScale *= detector.scaleFactor; return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                if (pinchScale > 1.15f) {
                    scaleIdx = 1; applyScale(); indicate("Crop")
                } else if (pinchScale < 0.87f) {
                    scaleIdx = 0; applyScale(); indicate("Fit to screen")
                }
            }
        })

        b.touch.setOnTouchListener { _, ev ->
            sd.onTouchEvent(ev)
            gd.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (holding2x) {
                    holding2x = false
                    player?.setRate(speed)
                    b.speedBadge.visibility = View.GONE
                }
                if (mode == Mode.SEEK) {
                    seekTo(seekTarget)
                    handler.postDelayed(hideIndicator, 500)
                }
                mode = Mode.NONE
                pinching = false
            }
            true
        }
    }

    private var pinching = false
    private var seekSide = 0
    private var seekAccum = 0
    private var seekWindowUntil = 0L
    private var lastSeekDown = -1L
    private val hideSeekBubbles = Runnable {
        b.seekLeft.visibility = View.GONE; b.seekRight.visibility = View.GONE; seekAccum = 0
    }

    /** -1 = left third, 1 = right third, 0 = middle */
    private fun sideOf(x: Float): Int {
        val w = b.touch.width
        return when {
            x < w / 3f -> -1
            x > w * 2 / 3f -> 1
            else -> 0
        }
    }

    private fun seekStep(e: MotionEvent) {
        if (e.downTime == lastSeekDown) return   // same tap reported twice
        lastSeekDown = e.downTime
        val p = player ?: return
        val side = sideOf(e.x)
        if (side == 0) return
        seekSide = side
        seekAccum += Prefs.seekStep
        seekTo(p.time + side * Prefs.seekStep * 1000L)
        seekWindowUntil = System.currentTimeMillis() + 700
        val bubble = if (side < 0) b.seekLeft else b.seekRight
        val other = if (side < 0) b.seekRight else b.seekLeft
        other.visibility = View.GONE
        bubble.text = if (side < 0) "«  ${seekAccum}s" else "${seekAccum}s  »"
        bubble.visibility = View.VISIBLE
        bubble.announceForAccessibility(if (side < 0) "Back $seekAccum seconds" else "Forward $seekAccum seconds")
        handler.removeCallbacks(hideSeekBubbles)
        handler.postDelayed(hideSeekBubbles, 800)
        buzz()
    }

    private fun currentSystemBrightness(): Float = try {
        android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
    } catch (_: Exception) {
        0.5f
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
