package com.sharad.grabbit

import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val vm: DownloadViewModel by viewModels()
    private val urlRegex = Regex("""https?://\S+""")

    private lateinit var urlInput: TextInputEditText
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var qualityGroup: ChipGroup
    private lateinit var qualityLabel: TextView
    private lateinit var downloadBtn: MaterialButton
    private lateinit var cancelBtn: MaterialButton
    private lateinit var cookiesBtn: MaterialButton
    private lateinit var updateBtn: MaterialButton
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var statusText: TextView
    private lateinit var engineText: TextView
    private lateinit var logText: TextView

    private val pickCookies = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importCookies(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urlInput = findViewById(R.id.urlInput)
        modeGroup = findViewById(R.id.modeGroup)
        qualityGroup = findViewById(R.id.qualityGroup)
        qualityLabel = findViewById(R.id.qualityLabel)
        downloadBtn = findViewById(R.id.downloadBtn)
        cancelBtn = findViewById(R.id.cancelBtn)
        cookiesBtn = findViewById(R.id.cookiesBtn)
        updateBtn = findViewById(R.id.updateBtn)
        progressBar = findViewById(R.id.progressBar)
        statusText = findViewById(R.id.statusText)
        engineText = findViewById(R.id.engineText)
        logText = findViewById(R.id.logText)

        findViewById<MaterialButton>(R.id.pasteBtn).setOnClickListener { pasteFromClipboard() }

        modeGroup.addOnButtonCheckedListener { _, _, _ ->
            val video = modeGroup.checkedButtonId == R.id.modeVideo
            qualityGroup.visibility = if (video) View.VISIBLE else View.GONE
            qualityLabel.visibility = qualityGroup.visibility
        }

        downloadBtn.setOnClickListener {
            val text = urlInput.text?.toString().orEmpty()
            val url = urlRegex.find(text)?.value
            if (url == null) {
                statusText.text = "Paste a link first"
                return@setOnClickListener
            }
            val mode = if (modeGroup.checkedButtonId == R.id.modeAudio) Mode.AUDIO else Mode.VIDEO
            val height = when (qualityGroup.checkedChipId) {
                R.id.q1080 -> 1080
                R.id.q720 -> 720
                R.id.q480 -> 480
                else -> null
            }
            vm.download(url, mode, height)
        }
        cancelBtn.setOnClickListener { vm.cancel() }
        updateBtn.setOnClickListener { vm.updateEngine() }
        cookiesBtn.setOnClickListener {
            if (vm.state.value.hasCookies) vm.removeCookies()
            else pickCookies.launch(arrayOf("text/plain", "*/*"))
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { render(it) }
            }
        }

        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        urlRegex.find(shared)?.value?.let {
            urlInput.setText(it)
            statusText.text = "Link received — choose Video or Audio and tap Download"
        }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val url = urlRegex.find(clip)?.value
        if (url != null) urlInput.setText(url) else statusText.text = "No link in clipboard"
    }

    private fun render(s: UiState) {
        engineText.text = s.engine
        if (s.status.isNotEmpty()) statusText.text = s.status
        logText.text = s.log
        logText.visibility = if (s.log.isBlank()) View.GONE else View.VISIBLE
        downloadBtn.isEnabled = s.ready && !s.busy
        updateBtn.isEnabled = !s.busy
        cancelBtn.visibility = if (s.busy) View.VISIBLE else View.GONE
        cookiesBtn.text = if (s.hasCookies) "Remove cookies" else "Import cookies.txt"
        if (s.busy) {
            val wantIndeterminate = s.progress !in 0..100
            if (progressBar.isIndeterminate != wantIndeterminate) {
                progressBar.visibility = View.INVISIBLE
                progressBar.isIndeterminate = wantIndeterminate
            }
            progressBar.visibility = View.VISIBLE
            if (!wantIndeterminate) progressBar.setProgressCompat(s.progress, true)
        } else {
            progressBar.visibility = View.GONE
        }
    }
}
