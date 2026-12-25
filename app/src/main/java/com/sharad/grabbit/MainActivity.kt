package com.sharad.grabbit

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.tabs.TabLayout
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private val urlRegex = Regex("""https?://[^\s"'<>]+""")

    private lateinit var urlInput: TextInputEditText
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var qualityGroup: ChipGroup
    private lateinit var audioGroup: ChipGroup
    private lateinit var videoOptions: View
    private lateinit var audioOptions: View
    private lateinit var subsSwitch: MaterialSwitch
    private lateinit var playlistSwitch: MaterialSwitch
    private lateinit var cookiesBtn: MaterialButton
    private lateinit var updateBtn: MaterialButton
    private lateinit var clearBtn: MaterialButton
    private lateinit var engineText: TextView
    private lateinit var emptyText: TextView
    private lateinit var downloadsHeader: TextView
    private lateinit var jobsList: LinearLayout

    private lateinit var tabs: TabLayout
    private lateinit var downloadPane: View
    private lateinit var convertPane: View
    private lateinit var sourceCard: View
    private lateinit var sourceName: TextView
    private lateinit var sourceInfo: TextView
    private lateinit var convFormatGroup: ChipGroup
    private lateinit var bitrateGroup: ChipGroup
    private lateinit var bitrateLabel: View
    private lateinit var bitrateScroll: View
    private lateinit var bitrateHint: TextView
    private lateinit var convertBtn: MaterialButton


    private val rows = LinkedHashMap<String, Row>()

    private class Row(val view: View) {
        val title: TextView = view.findViewById(R.id.jobTitle)
        val options: TextView = view.findViewById(R.id.jobOptions)
        val detail: TextView = view.findViewById(R.id.jobDetail)
        val bar: LinearProgressIndicator = view.findViewById(R.id.jobBar)
        val action: MaterialButton = view.findViewById(R.id.jobAction)
        val remove: MaterialButton = view.findViewById(R.id.jobRemove)
    }

    private val pickCookies = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        Engine.cookieFile(this@MainActivity).outputStream().use { input.copyTo(it) }
                    }
                    "Cookies imported — used for every download"
                } catch (e: Exception) {
                    "Could not import cookies: ${e.message}"
                }
            }
            toast(msg)
            refreshCookiesButton()
        }
    }

    private val pickVideos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onVideosPicked(uris)
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urlInput = findViewById(R.id.urlInput)
        modeGroup = findViewById(R.id.modeGroup)
        qualityGroup = findViewById(R.id.qualityGroup)
        audioGroup = findViewById(R.id.audioGroup)
        videoOptions = findViewById(R.id.videoOptions)
        audioOptions = findViewById(R.id.audioOptions)
        subsSwitch = findViewById(R.id.subsSwitch)
        playlistSwitch = findViewById(R.id.playlistSwitch)
        cookiesBtn = findViewById(R.id.cookiesBtn)
        updateBtn = findViewById(R.id.updateBtn)
        clearBtn = findViewById(R.id.clearBtn)
        engineText = findViewById(R.id.engineText)
        emptyText = findViewById(R.id.emptyText)
        downloadsHeader = findViewById(R.id.downloadsHeader)
        jobsList = findViewById(R.id.jobsList)

        tabs = findViewById(R.id.tabs)
        downloadPane = findViewById(R.id.downloadPane)
        convertPane = findViewById(R.id.convertPane)
        sourceCard = findViewById(R.id.sourceCard)
        sourceName = findViewById(R.id.sourceName)
        sourceInfo = findViewById(R.id.sourceInfo)
        convFormatGroup = findViewById(R.id.convFormatGroup)
        bitrateGroup = findViewById(R.id.bitrateGroup)
        bitrateLabel = findViewById(R.id.bitrateLabel)
        bitrateScroll = findViewById(R.id.bitrateScroll)
        bitrateHint = findViewById(R.id.bitrateHint)
        convertBtn = findViewById(R.id.convertBtn)

        applyOptions(OptionsStore.load(this))
        setupConverter()
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = showTab(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        val startTab = savedInstanceState?.getInt("tab") ?: 0
        tabs.getTabAt(startTab)?.select()
        showTab(startTab)

        modeGroup.addOnButtonCheckedListener { _, _, _ -> showModeOptions() }
        audioGroup.setOnCheckedStateChangeListener { _, _ -> updateAudioHint() }
        updateAudioHint()
        findViewById<MaterialButton>(R.id.pasteBtn).setOnClickListener { pasteFromClipboard() }
        findViewById<MaterialButton>(R.id.downloadBtn).setOnClickListener { startDownloads() }
        clearBtn.setOnClickListener { DownloadRepo.clearFinished() }
        updateBtn.setOnClickListener { Engine.update(this) }
        cookiesBtn.setOnClickListener {
            val f = Engine.cookieFile(this)
            if (f.exists()) {
                f.delete()
                toast("Cookies removed")
                refreshCookiesButton()
            } else {
                pickCookies.launch(arrayOf("text/plain", "*/*"))
            }
        }
        refreshCookiesButton()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Engine.status.collect { engineText.text = it } }
                launch {
                    combine(DownloadRepo.jobs, Engine.updating) { jobs, upd -> jobs to upd }
                        .collect { (jobs, upd) ->
                            renderJobs(jobs)
                            updateBtn.isEnabled = !upd && jobs.none { it.active }
                        }
                }
            }
        }

        handleShare(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tabs.selectedTabPosition)
    }

    private fun showTab(position: Int) {
        downloadPane.visibility = if (position == 0) View.VISIBLE else View.GONE
        convertPane.visibility = if (position == 1) View.VISIBLE else View.GONE
    }

    // ---------- video → audio converter ----------

    private class Picked(val uri: Uri, val name: String) {
        var info: AudioInfo? = null
        var status: String = "reading…"   // reading… / ok / no audio / unreadable
    }

    private val picked = mutableListOf<Picked>()
    private var autoChipId = View.NO_ID

    private fun setupConverter() {
        val prefs = getSharedPreferences("options", MODE_PRIVATE)
        convFormatGroup.check(
            when (prefs.getString("conv_format", "mp3")) {
                "m4a" -> R.id.cM4a; "opus" -> R.id.cOpus; "best" -> R.id.cOriginal; else -> R.id.cMp3
            }
        )
        convFormatGroup.setOnCheckedStateChangeListener { _, _ ->
            prefs.edit().putString("conv_format", convFormat()).apply()
            rebuildBitrates()
            renderPicked()
        }
        findViewById<MaterialButton>(R.id.pickVideoBtn).setOnClickListener {
            pickVideos.launch(arrayOf("video/*", "audio/*"))
        }
        findViewById<MaterialButton>(R.id.clearPickedBtn).setOnClickListener {
            picked.clear()
            renderPicked()
            rebuildBitrates()
        }
        convertBtn.setOnClickListener { startConversion() }
        rebuildBitrates()
        renderPicked()
    }

    private fun convFormat(): String = when (convFormatGroup.checkedChipId) {
        R.id.cM4a -> "m4a"; R.id.cOpus -> "opus"; R.id.cOriginal -> "best"; else -> "mp3"
    }

    private fun onVideosPicked(uris: List<Uri>) {
        val known = picked.map { it.uri }.toSet()
        val fresh = uris.filter { it !in known }.map { uri ->
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            Picked(uri, AudioProbe.displayName(this, uri))
        }
        if (fresh.isEmpty()) return
        picked.addAll(fresh)
        renderPicked()
        rebuildBitrates()
        lifecycleScope.launch {
            for (p in fresh) {
                val result = withContext(Dispatchers.IO) {
                    try { Result.success(AudioProbe.probe(this@MainActivity, p.uri)) } catch (e: Exception) { Result.failure(e) }
                }
                result.onSuccess { info ->
                    p.info = info
                    p.status = if (info == null) "no audio" else "ok"
                }.onFailure { p.status = "unreadable" }
                renderPicked()
            }
            rebuildBitrates()
        }
    }

    private fun isAuto(): Boolean = bitrateGroup.checkedChipId == autoChipId

    private fun chosenKbps(): Int? =
        bitrateGroup.findViewById<Chip>(bitrateGroup.checkedChipId)?.tag as? Int

    private fun renderPicked() {
        val usable = picked.filter { it.status != "no audio" }
        sourceCard.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        findViewById<View>(R.id.clearPickedBtn).visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        sourceName.text = when (picked.size) {
            0 -> ""
            1 -> picked[0].name
            else -> "${picked.size} files selected"
        }
        val format = convFormat()
        val lines = picked.take(20).map { p ->
            val target = when {
                format == "best" -> "copy as is"
                p.status == "ok" && isAuto() -> "→ ${AudioProbe.bestBitrate(format, p.info)} kbps"
                p.status == "ok" -> "→ ${chosenKbps() ?: AudioProbe.bestBitrate(format, p.info)} kbps"
                else -> ""
            }
            val detail = when (p.status) {
                "ok" -> p.info!!.describe()
                "no audio" -> "no audio track — will be skipped"
                "unreadable" -> "couldn't read details (will still try)"
                else -> "reading…"
            }
            if (picked.size == 1) "$detail  $target" else "• ${p.name}\n   $detail  $target"
        }
        sourceInfo.text = lines.joinToString("\n") +
            if (picked.size > 20) "\n…and ${picked.size - 20} more" else ""
        convertBtn.isEnabled = usable.isNotEmpty()
        convertBtn.text = when (usable.size) {
            0, 1 -> getString(R.string.convert)
            else -> "Convert ${usable.size} files"
        }
    }

    private fun rebuildBitrates() {
        val format = convFormat()
        val previousFixed = if (bitrateGroup.childCount > 0 && !isAuto()) chosenKbps() else null
        bitrateGroup.removeAllViews()
        if (format == "best") {
            bitrateLabel.visibility = View.GONE
            bitrateScroll.visibility = View.GONE
            bitrateHint.text = "Copies the audio exactly as it is in each video: fastest, no quality loss. " +
                "The file type follows the source (AAC → .m4a, Opus → .opus)."
            return
        }
        bitrateLabel.visibility = View.VISIBLE
        bitrateScroll.visibility = View.VISIBLE

        val single = picked.singleOrNull()?.takeIf { it.status == "ok" }
        val autoChip = layoutInflater.inflate(R.layout.item_chip, bitrateGroup, false) as Chip
        autoChip.id = View.generateViewId()
        autoChipId = autoChip.id
        autoChip.text = single?.let { "Auto (${AudioProbe.bestBitrate(format, it.info)} kbps) ✓" } ?: "Auto (best per file) ✓"
        bitrateGroup.addView(autoChip)

        val options = AudioProbe.bitratesFor[format].orEmpty()
        for (kbps in options) {
            val chip = layoutInflater.inflate(R.layout.item_chip, bitrateGroup, false) as Chip
            chip.id = View.generateViewId()
            chip.tag = kbps
            chip.text = "$kbps kbps"
            bitrateGroup.addView(chip)
        }
        val keep = previousFixed?.takeIf { it in options }
        if (keep != null) {
            for (i in 0 until bitrateGroup.childCount) {
                val c = bitrateGroup.getChildAt(i) as Chip
                if (c.tag == keep) c.isChecked = true
            }
        } else {
            autoChip.isChecked = true
        }
        bitrateGroup.setOnCheckedStateChangeListener { _, _ -> renderPicked() }

        val info = single?.info
        val src = info?.kbps
        val best = AudioProbe.bestBitrate(format, info)
        bitrateHint.text = when {
            picked.isEmpty() -> "Choose one or more videos. Auto picks the best bitrate for each file."
            picked.size > 1 -> "Auto gives every file the highest bitrate that's useful for its own audio " +
                "(never more than the source, so files don't grow for nothing)."
            info == null -> "Couldn't detect the source audio, so Auto uses the highest bitrate."
            info.lossless -> "The source audio is lossless, so Auto uses the highest bitrate."
            src == null -> "Couldn't measure the source bitrate, so Auto uses the highest."
            best != null && src > best -> "Source audio is about $src kbps; $best kbps is the highest this format allows."
            else -> "Source audio is about $src kbps, so $best kbps keeps its full quality. " +
                "Anything higher only makes the file bigger."
        }
    }

    private fun startConversion() {
        val format = convFormat()
        val todo = picked.filter { it.status != "no audio" }
        if (todo.isEmpty()) return
        val auto = format != "best" && isAuto()
        val fixed = if (format == "best" || auto) null else chosenKbps()
        maybeAskNotifications()
        for (p in todo) {
            val kbps = when {
                format == "best" -> null
                auto -> if (p.status == "ok") AudioProbe.bestBitrate(format, p.info) else null
                else -> fixed
            }
            DownloadRepo.enqueueConvert(
                this, p.uri, p.name,
                DlOptions(
                    mode = Mode.AUDIO, audioFormat = format, bitrateKbps = kbps,
                    autoBitrate = auto && kbps == null,
                ),
            )
        }
        toast(if (todo.size == 1) "Conversion started" else "${todo.size} files added to the queue")
        picked.clear()
        renderPicked()
        rebuildBitrates()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    // ---------- options ----------

    private fun applyOptions(o: DlOptions) {
        modeGroup.check(if (o.mode == Mode.AUDIO) R.id.modeAudio else R.id.modeVideo)
        qualityGroup.check(
            when (o.maxHeight) {
                2160 -> R.id.q2160; 1440 -> R.id.q1440; 1080 -> R.id.q1080
                720 -> R.id.q720; 480 -> R.id.q480; 360 -> R.id.q360
                else -> R.id.qBest
            }
        )
        audioGroup.check(
            when (o.audioFormat) {
                "mp3" -> R.id.aMp3; "m4a" -> R.id.aM4a; "opus" -> R.id.aOpus
                "flac" -> R.id.aFlac; "wav" -> R.id.aWav; else -> R.id.aBest
            }
        )
        subsSwitch.isChecked = o.subtitles
        playlistSwitch.isChecked = o.playlist
        showModeOptions()
    }

    private fun currentOptions(): DlOptions {
        val audio = modeGroup.checkedButtonId == R.id.modeAudio
        return DlOptions(
            mode = if (audio) Mode.AUDIO else Mode.VIDEO,
            maxHeight = when (qualityGroup.checkedChipId) {
                R.id.q2160 -> 2160; R.id.q1440 -> 1440; R.id.q1080 -> 1080
                R.id.q720 -> 720; R.id.q480 -> 480; R.id.q360 -> 360
                else -> null
            },
            audioFormat = when (audioGroup.checkedChipId) {
                R.id.aMp3 -> "mp3"; R.id.aM4a -> "m4a"; R.id.aOpus -> "opus"
                R.id.aFlac -> "flac"; R.id.aWav -> "wav"; else -> "best"
            },
            subtitles = !audio && subsSwitch.isChecked,
            playlist = playlistSwitch.isChecked,
        )
    }

    private fun updateAudioHint() {
        findViewById<TextView>(R.id.audioHint).text = when (audioGroup.checkedChipId) {
            R.id.aMp3, R.id.aM4a, R.id.aOpus ->
                "Re-encodes the best stream at top quality. Handy for older players, but it can't sound better than Best (original)."
            R.id.aFlac, R.id.aWav ->
                "Lossless container for editing apps. Big files; sound quality is the same as Best (original)."
            else ->
                "Highest quality: saves the site's best audio stream untouched, with no re-encoding. " +
                    "YouTube gives Opus ~160 kbps, or AAC 256 kbps for YouTube Music Premium (import your cookies)."
        }
    }

    private fun showModeOptions() {
        val audio = modeGroup.checkedButtonId == R.id.modeAudio
        videoOptions.visibility = if (audio) View.GONE else View.VISIBLE
        audioOptions.visibility = if (audio) View.VISIBLE else View.GONE
    }

    // ---------- downloads ----------

    private fun extractUrls(text: String): List<String> =
        urlRegex.findAll(text).map { it.value.trimEnd('.', ',', ')', ']') }.distinct().toList()

    private fun startDownloads() {
        val urls = extractUrls(urlInput.text?.toString().orEmpty())
        if (urls.isEmpty()) {
            toast("Paste at least one link first")
            return
        }
        maybeAskNotifications()
        val opts = currentOptions()
        OptionsStore.save(this, opts)
        val added = DownloadRepo.enqueue(this, urls, opts)
        urlInput.setText("")
        toast(
            when (added) {
                0 -> "Already downloading"
                1 -> "Download started"
                else -> "$added downloads added"
            }
        )
    }

    private fun maybeAskNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun renderJobs(jobs: List<DlJob>) {
        val ids = jobs.map { it.id }.toSet()
        rows.keys.filter { it !in ids }.forEach { id -> jobsList.removeView(rows.remove(id)!!.view) }

        jobs.forEachIndexed { index, job ->
            val row = rows.getOrPut(job.id) {
                Row(layoutInflater.inflate(R.layout.item_download, jobsList, false))
            }
            if (jobsList.indexOfChild(row.view) != index) {
                jobsList.removeView(row.view)
                jobsList.addView(row.view, index)
            }
            bindRow(row, job)
        }

        val activeCount = jobs.count { it.active }
        downloadsHeader.text = if (activeCount > 0) "${getString(R.string.downloads)} · $activeCount active" else getString(R.string.downloads)
        emptyText.visibility = if (jobs.isEmpty()) View.VISIBLE else View.GONE
        clearBtn.visibility = if (jobs.any { !it.active }) View.VISIBLE else View.GONE
    }

    private fun bindRow(row: Row, job: DlJob) {
        row.title.text = job.title
        row.options.text = job.options.label()
        row.detail.text = job.detail

        when (job.state) {
            JobState.QUEUED, JobState.RUNNING, JobState.SAVING -> {
                val indeterminate = job.progress !in 0..100
                if (row.bar.visibility != View.VISIBLE || row.bar.isIndeterminate != indeterminate) {
                    row.bar.visibility = View.INVISIBLE
                    row.bar.isIndeterminate = indeterminate
                    row.bar.visibility = View.VISIBLE
                }
                if (!indeterminate) row.bar.setProgressCompat(job.progress, true)
                row.action.text = "Cancel"
                row.action.visibility = View.VISIBLE
                row.action.setOnClickListener { DownloadRepo.cancel(this, job.id) }
                row.remove.visibility = View.GONE
            }
            JobState.DONE -> {
                row.bar.visibility = View.GONE
                row.action.text = "Open"
                row.action.visibility = if (job.savedUri != null) View.VISIBLE else View.GONE
                row.action.setOnClickListener { openFile(job) }
                row.remove.visibility = View.VISIBLE
                row.remove.setOnClickListener { DownloadRepo.remove(this, job.id) }
            }
            JobState.FAILED, JobState.CANCELLED -> {
                row.bar.visibility = View.GONE
                row.action.text = "Retry"
                row.action.visibility = View.VISIBLE
                row.action.setOnClickListener { DownloadRepo.retry(this, job.id) }
                row.remove.visibility = View.VISIBLE
                row.remove.setOnClickListener { DownloadRepo.remove(this, job.id) }
            }
        }
    }

    private fun openFile(job: DlJob) {
        val uri = job.savedUri ?: return
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, job.savedMime ?: "*/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: ActivityNotFoundException) {
            toast("No app can open this file")
        }
    }

    // ---------- input ----------

    private fun appendUrls(urls: List<String>) {
        if (urls.isEmpty()) return
        val existing = extractUrls(urlInput.text?.toString().orEmpty())
        val merged = (existing + urls).distinct()
        urlInput.setText(merged.joinToString("\n"))
        urlInput.setSelection(urlInput.text?.length ?: 0)
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val urls = extractUrls(shared)
        if (urls.isNotEmpty()) {
            if (::tabs.isInitialized) tabs.getTabAt(0)?.select()
            appendUrls(urls)
            toast("Link added — pick your options and tap Download")
        }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip
        val text = buildString {
            if (clip != null) for (i in 0 until clip.itemCount) {
                append(clip.getItemAt(i).coerceToText(this@MainActivity)).append('\n')
            }
        }
        val urls = extractUrls(text)
        if (urls.isEmpty()) toast("No link in clipboard") else appendUrls(urls)
    }

    private fun refreshCookiesButton() {
        cookiesBtn.text = if (Engine.cookieFile(this).exists()) "Remove cookies" else getString(R.string.import_cookies)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
