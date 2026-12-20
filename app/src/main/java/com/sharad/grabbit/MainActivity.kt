package com.sharad.grabbit

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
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
import com.google.android.material.chip.ChipGroup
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

        applyOptions(OptionsStore.load(this))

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
        downloadsHeader.text = if (activeCount > 0) "Downloads · $activeCount active" else getString(R.string.downloads)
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
