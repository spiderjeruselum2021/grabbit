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
import androidx.appcompat.view.ActionMode
import java.io.File
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sharad.vplayer.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private var folders: List<Folder> = emptyList()
    private var openFolderId: String? = null
    private var allVideos: List<Video> = emptyList()
    private var treeDir: String? = null      // folder-tree mode: current directory (null = storage roots)

    private fun storageRoots(): List<Pair<String, String>> {
        val out = mutableListOf("Internal storage" to android.os.Environment.getExternalStorageDirectory().absolutePath)
        getExternalFilesDirs(null).drop(1).filterNotNull().forEach {
            out += "SD card" to it.absolutePath.substringBefore("/Android/")
        }
        return out.filter { (_, p) -> allVideos.any { v -> v.path?.startsWith("$p/") == true } }
    }

    /** Go up one level in tree mode. Returns false if already at the top. */
    private fun treeUp(): Boolean {
        val dir = treeDir ?: return false
        val roots = storageRoots()
        if (roots.any { it.second == dir }) {
            if (roots.size <= 1) return false
            treeDir = null; return true
        }
        treeDir = File(dir).parent
        return true
    }
    private val thumbs = LruCache<Long, Bitmap>(120)
    private val adapter = ListAdapter()
    private val selColor by lazy {
        val tv = android.util.TypedValue()
        theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, tv, true)
        (tv.data and 0x00FFFFFF) or 0x33000000
    }
    private val selected = LinkedHashSet<Long>()
    private var actionMode: ActionMode? = null
    private val ops by lazy { FileOps(this) { actionMode?.finish(); refresh() } }

    private fun currentVideos(): List<Video> = adapter.videoList()
    private fun selectedVideos(): List<Video> = currentVideos().filter { it.id in selected }
    private fun allFolders(): List<File> =
        allVideos.mapNotNull { v -> v.path?.let { File(it).parentFile } }.distinctBy { it.absolutePath }

    private fun toggle(v: Video) {
        if (!selected.add(v.id)) selected.remove(v.id)
        if (selected.isEmpty()) { actionMode?.finish(); return }
        actionMode?.title = "${selected.size} selected"
        actionMode?.invalidate()
        adapter.notifyItemRangeChanged(0, adapter.itemCount, "sel")
    }

    private val modeCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.selection, menu); return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.findItem(R.id.s_rename).isVisible = selected.size == 1
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val vids = selectedVideos()
            when (item.itemId) {
                R.id.s_all -> {
                    currentVideos().forEach { selected.add(it.id) }
                    mode.title = "${selected.size} selected"; mode.invalidate()
                    adapter.notifyItemRangeChanged(0, adapter.itemCount, "sel")
                }
                R.id.s_move, R.id.s_copy -> if (ops.ensureAccess()) {
                    val copy = item.itemId == R.id.s_copy
                    ops.pickFolder(if (copy) "Copy to" else "Move to", allFolders()) { dest ->
                        ops.moveOrCopy(vids, dest, copy)
                    }
                }
                R.id.s_watched, R.id.s_unwatched -> {
                    val w = item.itemId == R.id.s_watched
                    vids.forEach { Prefs.setWatched(this@MainActivity, it.key, w) }
                    mode.finish(); render()
                }
                R.id.s_rename -> if (ops.ensureAccess()) vids.firstOrNull()?.let { ops.rename(it) }
                R.id.s_delete -> if (ops.ensureAccess()) ops.delete(vids)
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            selected.clear()
            adapter.notifyItemRangeChanged(0, adapter.itemCount, "sel")
        }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.init(this)
        Prefs.styleActivity(this)
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        setSupportActionBar(b.toolbar)
        b.list.layoutManager = GridLayoutManager(this, 1)
        b.list.adapter = adapter
        b.grant.setOnClickListener { askPermission() }
        openFolderId = savedInstanceState?.getString("folder")
        treeDir = savedInstanceState?.getString("tree")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (Prefs.folderMode == 1 && treeUp()) {
                    actionMode?.finish()
                    render()
                } else if (Prefs.folderMode == 0 && openFolderId != null) {
                    actionMode?.finish()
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
        outState.putString("tree", treeDir)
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
            allVideos = all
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

    private fun setColumns(hasVideos: Boolean) {
        val glm = b.list.layoutManager as GridLayoutManager
        val gridCols = maxOf(2, (resources.configuration.screenWidthDp / 170))
        glm.spanCount = if (hasVideos && Prefs.viewMode == 2) gridCols else 1
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (adapter.isFolder(position)) glm.spanCount else 1
        }
        val pad = if (glm.spanCount > 1) (6 * resources.displayMetrics.density).toInt() else 0
        b.list.setPadding(pad, b.list.paddingTop, pad, b.list.paddingBottom)
    }

    private fun renderTree() {
        val roots = storageRoots()
        if (treeDir == null && roots.size == 1) treeDir = roots[0].second
        val dir = treeDir
        if (dir == null) {
            supportActionBar?.title = "Storage"
            supportActionBar?.subtitle = null
            supportActionBar?.setDisplayHomeAsUpEnabled(false)
            setColumns(false)
            adapter.setRows(roots.map { (label, p) ->
                Row.F(Folder(p, label, allVideos.filter { it.path?.startsWith("$p/") == true }))
            })
            b.empty.visibility = if (roots.isEmpty()) View.VISIBLE else View.GONE
            b.empty.text = "No videos found on this device."
            return
        }
        val under = allVideos.filter { it.path?.startsWith("$dir/") == true }
        val subNames = under.mapNotNull {
            val rel = it.path!!.removePrefix("$dir/")
            if ('/' in rel) rel.substringBefore('/') else null
        }.distinct().sortedBy { it.lowercase() }
        val subFolders = subNames.map { n ->
            Folder("$dir/$n", n, under.filter { it.path!!.startsWith("$dir/$n/") })
        }
        val direct = sortVideos(under.filter { File(it.path!!).parent == dir })
        val rootLabel = roots.firstOrNull { it.second == dir }?.first
        supportActionBar?.title = rootLabel ?: File(dir).name
        supportActionBar?.subtitle = if (rootLabel != null) null
            else dir.removePrefix(android.os.Environment.getExternalStorageDirectory().absolutePath)
        supportActionBar?.setDisplayHomeAsUpEnabled(rootLabel == null || roots.size > 1)
        setColumns(direct.isNotEmpty())
        adapter.setRows(subFolders.map { Row.F(it) } + direct.map { Row.V(it) })
        b.empty.visibility = if (subFolders.isEmpty() && direct.isEmpty()) View.VISIBLE else View.GONE
        b.empty.text = "No videos here."
    }

    private fun render() {
        if (Prefs.folderMode == 1) { renderTree(); return }
        supportActionBar?.subtitle = null
        val folder = folders.firstOrNull { it.id == openFolderId }
        if (openFolderId != null && folder == null) openFolderId = null
        setColumns(folder != null)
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

    /** Directory on disk for a folder row (tree rows use the path as id). */
    private fun folderDir(f: Folder): File? =
        if (f.id.startsWith("/")) File(f.id) else f.videos.firstOrNull()?.path?.let { File(it).parentFile }

    private fun folderMenu(f: Folder) {
        val dir = folderDir(f) ?: return
        val isRoot = storageRoots().any { it.second == dir.absolutePath }
        val opts = mutableListOf("Mark all as watched", "Mark all as not watched")
        if (!isRoot) { opts += "Rename folder"; opts += "Delete…" }
        AlertDialog.Builder(this).setTitle(f.name)
            .setItems(opts.toTypedArray()) { _, w ->
                when (w) {
                    0, 1 -> { f.videos.forEach { Prefs.setWatched(this, it.key, w == 0) }; render() }
                    2 -> if (ops.ensureAccess()) ops.renameFolder(dir, f.videos)
                    3 -> if (ops.ensureAccess()) ops.deleteFolder(dir, f.videos)
                }
            }.show()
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
            android.R.id.home -> {
                actionMode?.finish()
                if (Prefs.folderMode == 1) treeUp() else openFolderId = null
                render()
            }
            R.id.m_folders -> {
                val names = arrayOf("All video folders (one list)", "Folder tree (browse folders and subfolders)")
                AlertDialog.Builder(this).setTitle("Folder view")
                    .setSingleChoiceItems(names, Prefs.folderMode) { d, w ->
                        d.dismiss(); Prefs.setFolderMode(this, w)
                        openFolderId = null; treeDir = null; render()
                    }.show()
            }
            R.id.m_refresh -> refresh()
            R.id.m_hw -> {
                item.isChecked = !item.isChecked
                Prefs.setHw(this, item.isChecked)
            }
            R.id.m_theme -> {
                val names = arrayOf("System default", "Light", "Dark", "Black (AMOLED)")
                AlertDialog.Builder(this).setTitle("Theme")
                    .setSingleChoiceItems(names, Prefs.theme) { d, w ->
                        d.dismiss(); Prefs.setTheme(this, w); recreate()
                    }.show()
            }
            R.id.m_accent -> {
                val names = Prefs.ACCENTS.map { it.first }.toTypedArray()
                AlertDialog.Builder(this).setTitle("Accent colour")
                    .setSingleChoiceItems(names, Prefs.accent) { d, w ->
                        d.dismiss(); Prefs.setAccent(this, w); recreate()
                    }.show()
            }
            R.id.m_view -> {
                val names = arrayOf("List", "Details", "Grid")
                AlertDialog.Builder(this).setTitle("View videos as")
                    .setSingleChoiceItems(names, Prefs.viewMode) { d, w ->
                        Prefs.setViewMode(this, w); render(); d.dismiss()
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
        override fun getItemViewType(position: Int) = if (rows[position] is Row.F) 0 else 1 + Prefs.viewMode

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            val layout = when (viewType) {
                0 -> return FolderVH(inf.inflate(R.layout.item_folder, parent, false))
                2 -> R.layout.item_video_details
                3 -> R.layout.item_video_grid
                else -> R.layout.item_video
            }
            return VideoVH(inf.inflate(layout, parent, false), viewType)
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            val r = rows[position]
            if (payloads.isNotEmpty() && h is VideoVH && r is Row.V) h.bindSelection(r.v)
            else onBindViewHolder(h, position)
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.F -> (h as FolderVH).bind(r.f)
                is Row.V -> (h as VideoVH).bind(r.v, position)
            }
        }

        fun videoList(): List<Video> = rows.mapNotNull { (it as? Row.V)?.v }
        fun isFolder(position: Int): Boolean = rows.getOrNull(position) is Row.F
    }

    inner class FolderVH(v: View) : RecyclerView.ViewHolder(v) {
        private val name = v.findViewById<TextView>(R.id.name)
        private val count = v.findViewById<TextView>(R.id.count)
        fun bind(f: Folder) {
            name.text = f.name
            val newCount = f.videos.count { !Prefs.isWatched(this@MainActivity, it.key) }
            count.text = (if (f.videos.size == 1) "1 video" else "${f.videos.size} videos") +
                if (newCount > 0) "  •  $newCount new" else ""
            itemView.setOnClickListener {
                actionMode?.finish()
                if (Prefs.folderMode == 1) treeDir = f.id else openFolderId = f.id
                render(); b.list.scrollToPosition(0)
            }
            itemView.setOnLongClickListener { folderMenu(f); true }
        }
    }

    inner class VideoVH(v: View, private val type: Int) : RecyclerView.ViewHolder(v) {
        private val thumb = v.findViewById<ImageView>(R.id.thumb)
        private val dur: TextView? = v.findViewById(R.id.duration)
        private val prog = v.findViewById<ProgressBar>(R.id.progress)
        private val name = v.findViewById<TextView>(R.id.name)
        private val info = v.findViewById<TextView>(R.id.info)
        private val info2: TextView? = v.findViewById(R.id.info2)

        private val check: View? = v.findViewById(R.id.check)
        private val newDot: View? = v.findViewById(R.id.newDot)
        private val normalBg = v.background

        init {
            // rounded thumbnail corners
            v.findViewById<View>(R.id.thumbBox)?.clipToOutline = true
        }

        fun bindSelection(video: Video) {
            val on = video.id in selected
            check?.visibility = if (on) View.VISIBLE else View.GONE
            if (on) itemView.setBackgroundColor(selColor) else itemView.background = normalBg
        }

        fun bind(video: Video, position: Int) {
            name.text = video.name
            dur?.text = fmtTime(video.duration)
            dur?.visibility = if (video.duration > 0) View.VISIBLE else View.GONE
            val res = if (video.height > 0) "${minOf(video.width, video.height)}p" else ""
            when (type) {
                2 -> {
                    val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                        .format(java.util.Date(video.dateAdded * 1000))
                    info.text = listOf(fmtTime(video.duration), res, fmtSize(video.size), date)
                        .filter { it.isNotEmpty() }.joinToString("  •  ")
                    info2?.text = video.path?.substringBeforeLast('/') ?: ""
                }
                3 -> info.text = listOf(res, fmtSize(video.size)).filter { it.isNotEmpty() }.joinToString("  •  ")
                else -> info.text = listOf(res, fmtSize(video.size)).filter { it.isNotEmpty() }.joinToString("  •  ")
            }
            val p = Prefs.progress(this@MainActivity, video.key, video.duration)
            prog.visibility = if (p >= 0) View.VISIBLE else View.GONE
            if (p >= 0) prog.progress = p
            newDot?.visibility = if (p < 0 && !Prefs.isWatched(this@MainActivity, video.key)) View.VISIBLE else View.GONE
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
            bindSelection(video)
            itemView.setOnClickListener {
                if (actionMode != null) { toggle(video); return@setOnClickListener }
                val list = adapter.videoList()
                val idx = list.indexOfFirst { it.id == video.id }.coerceAtLeast(0)
                play(list, idx)
            }
            itemView.setOnLongClickListener {
                if (actionMode == null) {
                    actionMode = startSupportActionMode(modeCallback)
                }
                toggle(video)
                true
            }
        }
    }
}
