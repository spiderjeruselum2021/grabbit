package com.sharad.vplayer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sharad.vplayer.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private var folders: List<Folder> = emptyList()
    private var openFolderId: String? = null
    private val thumbs = LruCache<Long, Bitmap>(120)
    private val adapter = ListAdapter()

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        setSupportActionBar(b.toolbar)
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        b.grant.setOnClickListener { askPermission() }
        openFolderId = savedInstanceState?.getString("folder")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (openFolderId != null) {
                    openFolderId = null
                    render()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        if (!hasPermission()) askPermission()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("folder", openFolderId)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun perms(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun hasPermission(): Boolean = perms().any {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun askPermission() = permLauncher.launch(perms())

    private fun refresh() {
        if (!hasPermission()) {
            folders = emptyList()
            b.grant.visibility = View.VISIBLE
            b.empty.visibility = View.VISIBLE
            b.empty.text = "VxPlayer needs access to your videos to list them."
            adapter.setRows(emptyList())
            supportActionBar?.title = getString(R.string.app_name)
            return
        }
        b.grant.visibility = View.GONE
        lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { VideoRepo.load(this@MainActivity) }
            folders = all.groupBy { it.bucketId }
                .map { (id, v) -> Folder(id, v.first().folder, v) }
                .sortedBy { it.name.lowercase() }
            render()
        }
    }

    private fun sortVideos(v: List<Video>): List<Video> = when (Prefs.sort) {
        1 -> v.sortedByDescending { it.dateAdded }
        2 -> v.sortedByDescending { it.size }
        3 -> v.sortedByDescending { it.duration }
        else -> v.sortedBy { it.name.lowercase() }
    }

    private fun render() {
        val folder = folders.firstOrNull { it.id == openFolderId }
        if (openFolderId != null && folder == null) openFolderId = null
        if (folder == null) {
            supportActionBar?.title = "Folders"
            supportActionBar?.setDisplayHomeAsUpEnabled(false)
            adapter.setRows(folders.map { Row.F(it) })
            b.empty.visibility = if (folders.isEmpty()) View.VISIBLE else View.GONE
            b.empty.text = "No videos found on this device."
        } else {
            supportActionBar?.title = folder.name
            supportActionBar?.setDisplayHomeAsUpEnabled(true)
            adapter.setRows(sortVideos(folder.videos).map { Row.V(it) })
            b.empty.visibility = View.GONE
        }
    }

    private fun play(list: List<Video>, index: Int) {
        Playlist.items = list.map { PlayItem(it.name, it.uri, it.path) }
        val v = list[index]
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .setData(v.uri)
                .putExtra(PlayerActivity.EXTRA_INDEX, index)
                .putExtra(PlayerActivity.EXTRA_FROM_LIST, true)
        )
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        menu.findItem(R.id.m_hw).isChecked = Prefs.hwDefault
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> { openFolderId = null; render() }
            R.id.m_refresh -> refresh()
            R.id.m_hw -> {
                item.isChecked = !item.isChecked
                Prefs.setHw(this, item.isChecked)
            }
            R.id.m_theme -> {
                val names = arrayOf("System default", "Light", "Dark")
                AlertDialog.Builder(this).setTitle("Theme")
                    .setSingleChoiceItems(names, Prefs.theme) { d, w ->
                        d.dismiss(); Prefs.setTheme(this, w)
                    }.show()
            }
            R.id.m_sort -> {
                val names = arrayOf("Name", "Date added", "Size", "Length")
                AlertDialog.Builder(this).setTitle("Sort videos by")
                    .setSingleChoiceItems(names, Prefs.sort) { d, w ->
                        Prefs.setSort(this, w); render(); d.dismiss()
                    }.show()
            }
            R.id.m_stream -> {
                val et = EditText(this).apply { hint = "https://… or rtsp://…"; setSingleLine() }
                AlertDialog.Builder(this).setTitle("Network stream").setView(et)
                    .setPositiveButton("Play") { _, _ ->
                        val url = et.text.toString().trim()
                        if (url.isNotEmpty()) {
                            Playlist.items = emptyList()
                            startActivity(Intent(this, PlayerActivity::class.java).setData(Uri.parse(url)))
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // ---------- list ----------

    sealed class Row {
        data class F(val f: Folder) : Row()
        data class V(val v: Video) : Row()
    }

    inner class ListAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        fun setRows(r: List<Row>) {
            rows = r
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.F) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return if (viewType == 0) FolderVH(inf.inflate(R.layout.item_folder, parent, false))
            else VideoVH(inf.inflate(R.layout.item_video, parent, false))
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.F -> (h as FolderVH).bind(r.f)
                is Row.V -> (h as VideoVH).bind(r.v, position)
            }
        }

        fun videoList(): List<Video> = rows.mapNotNull { (it as? Row.V)?.v }
    }

    inner class FolderVH(v: View) : RecyclerView.ViewHolder(v) {
        private val name = v.findViewById<TextView>(R.id.name)
        private val count = v.findViewById<TextView>(R.id.count)
        fun bind(f: Folder) {
            name.text = f.name
            count.text = if (f.videos.size == 1) "1 video" else "${f.videos.size} videos"
            itemView.setOnClickListener { openFolderId = f.id; render(); b.list.scrollToPosition(0) }
        }
    }

    inner class VideoVH(v: View) : RecyclerView.ViewHolder(v) {
        private val thumb = v.findViewById<ImageView>(R.id.thumb)
        private val dur = v.findViewById<TextView>(R.id.duration)
        private val prog = v.findViewById<ProgressBar>(R.id.progress)
        private val name = v.findViewById<TextView>(R.id.name)
        private val info = v.findViewById<TextView>(R.id.info)

        fun bind(video: Video, position: Int) {
            name.text = video.name
            dur.text = fmtTime(video.duration)
            dur.visibility = if (video.duration > 0) View.VISIBLE else View.GONE
            val res = if (video.height > 0) "${minOf(video.width, video.height)}p  •  " else ""
            info.text = res + fmtSize(video.size)
            val p = Prefs.progress(this@MainActivity, video.key, video.duration)
            prog.visibility = if (p >= 0) View.VISIBLE else View.GONE
            if (p >= 0) prog.progress = p
            name.alpha = if (p >= 0) 0.75f else 1f

            thumb.tag = video.id
            val cached = thumbs.get(video.id)
            if (cached != null) thumb.setImageBitmap(cached) else {
                thumb.setImageDrawable(null)
                lifecycleScope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        try {
                            contentResolver.loadThumbnail(video.uri, Size(320, 180), null)
                        } catch (e: Exception) {
                            null
                        }
                    }
                    if (bmp != null) {
                        thumbs.put(video.id, bmp)
                        if (thumb.tag == video.id) thumb.setImageBitmap(bmp)
                    }
                }
            }
            itemView.setOnClickListener {
                val list = adapter.videoList()
                val idx = list.indexOfFirst { it.id == video.id }.coerceAtLeast(0)
                play(list, idx)
            }
        }
    }
}
