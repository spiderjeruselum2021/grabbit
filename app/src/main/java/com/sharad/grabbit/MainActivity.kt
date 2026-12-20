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

    private var convUri: Uri? = null
    private var convName: String = ""
    private var convInfo: AudioInfo? = null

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

    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onVideoPicked(uri)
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
        }
        findViewById<MaterialButton>(R.id.pickVideoBtn).setOnClickListener {
            pickVideo.launch(arrayOf("video/*", "audio/*"))
        }
        convertBtn.setOnClickListener { startConversion() }
        rebuildBitrates()
    }

    private fun convFormat(): String = when (convFormatGroup.checkedChipId) {
        R.id.cM4a -> "m4a"; R.id.cOpus -> "opus"; R.id.cOriginal -> "best"; else -> "mp3"
    }

    private fun onVideoPicked(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
        convUri = uri
        convInfo = null
        convName = AudioProbe.displayName(this, uri)
        sourceCard.visibility = View.VISIBLE
        sourceName.text = convName
        sourceInfo.text = "Reading audio track…"
        convertBtn.isEnabled = false
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try { Result.success(AudioProbe.probe(this@MainActivity, uri)) } catch (e: Exception) { Result.failure(e) }
            }
            if (convUri != uri) return@launch
            result.onSuccess { info ->
                if (info == null) {
                    sourceInfo.text = "This file has no audio track."
                    convertBtn.isEnabled = false
                } else {
                    convInfo = info
                    sourceInfo.text = info.describe()
                    convertBtn.isEnabled = true
                }
            }.onFailure {
                sourceInfo.text = "Couldn't read the audio details, but you can still try converting."
                convertBtn.isEnabled = true
            }
            rebuildBitrates()
        }
    }

    private fun rebuildBitrates() {
        val format = convFormat()
        bitrateGroup.removeAllViews()
        if (format == "best") {
            bitrateLabel.visibility = View.GONE
            bitrateScroll.visibility = View.GONE
            bitrateHint.text = "Copies the audio exactly as it is in the video: fastest, no quality loss. " +
                "The file type follows the source (AAC → .m4a, Opus → .opus)."
            return
        }
        bitrateLabel.visibility = View.VISIBLE
        bitrateScroll.visibility = View.VISIBLE
        val info = convInfo
        val best = AudioProbe.bestBitrate(format, info)
        for (kbps in AudioProbe.bitratesFor[format].orEmpty()) {
            val chip = layoutInflater.inflate(R.layout.item_chip, bitrateGroup, false) as Chip
            chip.id = View.generateViewId()
            chip.tag = kbps
            chip.text = if (kbps == best) "$kbps kbps ✓" else "$kbps kbps"
            bitrateGroup.addView(chip)
            if (kbps == best) chip.isChecked = true
        }
        val src = info?.kbps
        bitrateHint.text = when {
            convUri == null -> "Choose a video and the best bitrate for it is picked automatically."
            info == null -> "Couldn't detect the source audio, so the highest bitrate is selected."
            info.lossless -> "The source audio is lossless, so the highest bitrate is selected."
            src == null -> "Couldn't measure the source bitrate, so the highest is selected."
            best != null && src > best -> "Source audio is about $src kbps; $best kbps is the highest this format allows."
            else -> "Source audio is about $src kbps, so $best kbps keeps its full quality. " +
                "Anything higher only makes the file bigger."
        }
    }

    private fun startConversion() {
        val uri = convUri ?: return
        val format = convFormat()
        val kbps = if (format == "best") null
        else bitrateGroup.findViewById<Chip>(bitrateGroup.checkedChipId)?.tag as? Int
            ?: AudioProbe.bestBitrate(format, convInfo)
        maybeAskNotifications()
        DownloadRepo.enqueueConvert(
            this, uri, convName,
            DlOptions(mode = Mode.AUDIO, audioFormat = format, bitrateKbps = kbps),
        )
        toast("Conversion started")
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
            when (o.audioFormat) { "m4a" -> R.id.aM4a; "opus" -> R.id.aOpus; else -> R.id.aMp3 }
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
            audioFormat = when (audioGroup.checkedChipId) { R.id.aM4a -> "m4a"; R.id.aOpus -> "opus"; else -> "mp3" },
            subtitles = !audio && subsSwitch.isChecked,
            playlist = playlistSwitch.isChecked,
        )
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
