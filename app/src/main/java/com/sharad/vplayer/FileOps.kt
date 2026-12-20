package com.sharad.vplayer

import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/** Move / copy / rename / delete video files, with a simple folder browser. */
class FileOps(private val act: AppCompatActivity, private val onDone: () -> Unit) {

    private val subtitleExt = listOf("srt", "ass", "ssa", "sub", "idx", "vtt", "smi")

    // ---------- permission ----------

    fun hasAccess(): Boolean = Environment.isExternalStorageManager()

    /** Returns true if access is already granted; otherwise explains and opens Settings. */
    fun ensureAccess(): Boolean {
        if (hasAccess()) return true
        AlertDialog.Builder(act)
            .setTitle("Allow file access")
            .setMessage(
                "To move, copy, rename or delete videos, Android needs you to turn on " +
                    "\"Allow access to manage all files\" for VxPlayer.\n\nTap Open settings, switch it on, then come back."
            )
            .setPositiveButton("Open settings") { _, _ ->
                try {
                    act.startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                            .setData(Uri.parse("package:" + act.packageName))
                    )
                } catch (_: Exception) {
                    act.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
        return false
    }

    // ---------- folder picker ----------

    private fun storageRoots(): List<Pair<String, File>> {
        val out = mutableListOf("Internal storage" to Environment.getExternalStorageDirectory())
        act.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { d ->
            // /storage/XXXX-XXXX/Android/data/<pkg>/files -> /storage/XXXX-XXXX
            val root = d.absolutePath.substringBefore("/Android/")
            out += "SD card" to File(root)
        }
        return out
    }

    fun pickFolder(title: String, recent: List<File>, onPicked: (File) -> Unit) {
        val roots = storageRoots()
        val folders = recent.distinctBy { it.absolutePath }.sortedBy { it.name.lowercase() }
        val labels = roots.map { "📁  Browse ${it.first}…" } + folders.map { "${it.name}   —   ${shortPath(it)}" }
        AlertDialog.Builder(act).setTitle(title)
            .setItems(labels.toTypedArray()) { _, w ->
                if (w < roots.size) browse(title, roots[w].second, roots.map { it.second }, onPicked)
                else onPicked(folders[w - roots.size])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun shortPath(f: File): String =
        f.absolutePath.removePrefix(Environment.getExternalStorageDirectory().absolutePath).ifEmpty { "/" }

    private fun browse(title: String, dir: File, roots: List<File>, onPicked: (File) -> Unit) {
        val isRoot = roots.any { it.absolutePath == dir.absolutePath }
        val subs = (dir.listFiles() ?: emptyArray())
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase() }
        val labels = (if (isRoot) emptyList() else listOf("⬆  Up one level")) + subs.map { "📁  " + it.name }
        val header = TextView(act).apply {
            text = shortPath(dir)
            setPadding(60, 30, 60, 10)
            textSize = 13f
        }
        AlertDialog.Builder(act)
            .setTitle(title)
            .setCustomTitle(LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(act).apply { text = title; textSize = 20f; setPadding(60, 40, 60, 0) })
                addView(header)
            })
            .setItems(labels.toTypedArray()) { _, w ->
                val next = if (!isRoot && w == 0) dir.parentFile ?: dir else subs[w - if (isRoot) 0 else 1]
                browse(title, next, roots, onPicked)
            }
            .setPositiveButton("Choose this folder") { _, _ -> onPicked(dir) }
            .setNeutralButton("New folder") { _, _ -> newFolder(dir) { browse(title, it, roots, onPicked) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun newFolder(parent: File, then: (File) -> Unit) {
        val et = EditText(act).apply { hint = "Folder name"; setSingleLine() }
        AlertDialog.Builder(act).setTitle("New folder").setView(et)
            .setPositiveButton("Create") { _, _ ->
                val name = et.text.toString().trim().replace("/", "_")
                if (name.isEmpty()) return@setPositiveButton
                val f = File(parent, name)
                if (f.exists() || f.mkdirs()) then(f) else toast("Couldn't create folder")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- operations ----------

    private fun uniqueTarget(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "$base ($i)" else "$base ($i).$ext")
            i++
        }
        return f
    }

    private fun companions(video: File): List<File> {
        val base = video.nameWithoutExtension
        val files = video.parentFile?.listFiles() ?: return emptyList()
        return files.filter { f ->
            f.isFile && f.extension.lowercase() in subtitleExt &&
                (f.nameWithoutExtension == base || f.nameWithoutExtension.startsWith("$base."))
        }
    }

    private fun transfer(src: File, target: File, copy: Boolean, progress: (Long) -> Unit): Boolean {
        if (!copy && src.renameTo(target)) return true
        return try {
            src.inputStream().use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress(done)
                    }
                }
            }
            target.setLastModified(src.lastModified())
            if (!copy) src.delete()
            true
        } catch (e: Exception) {
            target.delete()
            false
        }
    }

    fun moveOrCopy(videos: List<Video>, dest: File, copy: Boolean) {
        val verb = if (copy) "Copying" else "Moving"
        val msg = TextView(act).apply { setPadding(60, 40, 60, 40); textSize = 15f; text = "$verb…" }
        val dlg = AlertDialog.Builder(act).setTitle(if (copy) "Copy" else "Move").setView(msg)
            .setCancelable(false).show()
        act.lifecycleScope.launch {
            val scan = mutableListOf<String>()
            var ok = 0
            var failed = 0
            for ((i, v) in videos.withIndex()) {
                val path = v.path
                if (path == null) { failed++; continue }
                val src = File(path)
                if (src.parentFile?.absolutePath == dest.absolutePath) { ok++; continue }
                val total = src.length().coerceAtLeast(1)
                val target = uniqueTarget(dest, src.name)
                val good = withContext(Dispatchers.IO) {
                    var lastPct = -1
                    transfer(src, target, copy) { done ->
                        val pct = (done * 100 / total).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            act.runOnUiThread { msg.text = "$verb ${i + 1} of ${videos.size}\n${src.name}\n$pct%" }
                        }
                    }
                }
                if (good) {
                    ok++
                    scan += target.absolutePath
                    if (!copy) {
                        scan += src.absolutePath
                        Prefs.movePos(act, src.absolutePath, target.absolutePath)
                    }
                    withContext(Dispatchers.IO) {
                        for (c in companions(src)) {
                            val ct = uniqueTarget(dest, c.name)
                            transfer(c, ct, copy) {}
                        }
                    }
                } else failed++
            }
            msg.text = "Updating library…"
            scanPaths(scan)
            dlg.dismiss()
            val word = if (copy) "Copied" else "Moved"
            toast(if (failed == 0) "$word $ok video${if (ok == 1) "" else "s"}" else "$word $ok, failed $failed")
            onDone()
        }
    }

    fun rename(video: Video) {
        val path = video.path ?: return
        val src = File(path)
        val et = EditText(act).apply {
            setText(src.nameWithoutExtension); setSingleLine(); selectAll()
        }
        AlertDialog.Builder(act).setTitle("Rename").setView(et)
            .setPositiveButton("Rename") { _, _ ->
                val newBase = et.text.toString().trim().replace("/", "_")
                if (newBase.isEmpty() || newBase == src.nameWithoutExtension) return@setPositiveButton
                val ext = src.extension
                val target = File(src.parentFile, if (ext.isEmpty()) newBase else "$newBase.$ext")
                if (target.exists()) { toast("A file with that name already exists"); return@setPositiveButton }
                act.lifecycleScope.launch {
                    val subs = withContext(Dispatchers.IO) { companions(src) }
                    val good = withContext(Dispatchers.IO) { src.renameTo(target) }
                    if (!good) { toast("Couldn't rename"); return@launch }
                    withContext(Dispatchers.IO) {
                        for (c in subs) {
                            val rest = c.name.removePrefix(src.nameWithoutExtension)
                            c.renameTo(File(c.parentFile, newBase + rest))
                        }
                    }
                    Prefs.movePos(act, src.absolutePath, target.absolutePath)
                    scanPaths(listOf(src.absolutePath, target.absolutePath))
                    toast("Renamed")
                    onDone()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun delete(videos: List<Video>) {
        val n = videos.size
        AlertDialog.Builder(act)
            .setTitle("Delete $n video${if (n == 1) "" else "s"}?")
            .setMessage(
                (if (n == 1) videos[0].name + "\n\n" else "") +
                    "The file${if (n == 1) " is" else "s are"} permanently deleted from your phone. This can't be undone."
            )
            .setPositiveButton("Delete") { _, _ ->
                act.lifecycleScope.launch {
                    val scan = mutableListOf<String>()
                    var ok = 0
                    withContext(Dispatchers.IO) {
                        for (v in videos) {
                            val f = File(v.path ?: continue)
                            if (f.delete()) {
                                ok++; scan += f.absolutePath
                                Prefs.clearPos(act, f.absolutePath)
                            }
                        }
                    }
                    scanPaths(scan)
                    toast("Deleted $ok of $n")
                    onDone()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun renameFolder(dir: File, videos: List<Video>) {
        val et = EditText(act).apply { setText(dir.name); setSingleLine(); selectAll() }
        AlertDialog.Builder(act).setTitle("Rename folder").setView(et)
            .setPositiveButton("Rename") { _, _ ->
                val name = et.text.toString().trim().replace("/", "_")
                if (name.isEmpty() || name == dir.name) return@setPositiveButton
                val target = File(dir.parentFile, name)
                if (target.exists()) { toast("A folder with that name already exists"); return@setPositiveButton }
                act.lifecycleScope.launch {
                    val good = withContext(Dispatchers.IO) { dir.renameTo(target) }
                    if (!good) { toast("Couldn't rename folder"); return@launch }
                    val scan = mutableListOf<String>()
                    for (v in videos) {
                        val old = v.path ?: continue
                        val new = target.absolutePath + old.removePrefix(dir.absolutePath)
                        Prefs.movePos(act, old, new)
                        scan += old; scan += new
                    }
                    scanPaths(scan)
                    toast("Folder renamed")
                    onDone()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun deleteFolder(dir: File, videos: List<Video>) {
        val total = dir.walkTopDown().count { it.isFile }
        val others = (total - videos.size).coerceAtLeast(0)
        val n = videos.size
        AlertDialog.Builder(act)
            .setTitle("Delete from \"${dir.name}\"?")
            .setMessage(
                "This folder (with its subfolders) holds $n video${if (n == 1) "" else "s"}" +
                    (if (others > 0) " and $others other file${if (others == 1) "" else "s"}" else "") + ".\n\n" +
                    "• Delete videos only: removes just the videos and keeps everything else.\n" +
                    "• Delete whole folder: removes the folder and everything inside it.\n\n" +
                    "Deleted files can't be recovered."
            )
            .setPositiveButton("Delete whole folder") { _, _ -> doDeleteFolder(dir, videos, whole = true) }
            .setNeutralButton("Delete videos only") { _, _ -> doDeleteFolder(dir, videos, whole = false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun doDeleteFolder(dir: File, videos: List<Video>, whole: Boolean) {
        act.lifecycleScope.launch {
            val scan = mutableListOf<String>()
            val ok = withContext(Dispatchers.IO) {
                if (whole) {
                    val paths = dir.walkTopDown().filter { it.isFile }.map { it.absolutePath }.toList()
                    val good = dir.deleteRecursively()
                    scan += paths
                    good
                } else {
                    var all = true
                    for (v in videos) {
                        val f = File(v.path ?: continue)
                        if (f.delete()) scan += f.absolutePath else all = false
                    }
                    all
                }
            }
            videos.forEach { v -> v.path?.let { Prefs.clearPos(act, it); Prefs.setWatched(act, it, false) } }
            scanPaths(scan)
            toast(if (ok) "Deleted" else "Some files couldn't be deleted")
            onDone()
        }
    }

    private suspend fun scanPaths(paths: List<String>) {
        if (paths.isEmpty()) return
        withTimeoutOrNull(20_000) { suspendCancellableCoroutine<Unit> { cont ->
            var left = paths.size
            MediaScannerConnection.scanFile(act, paths.toTypedArray(), null) { _, _ ->
                synchronized(this) {
                    left--
                    if (left == 0 && cont.isActive) cont.resume(Unit)
                }
            }
        } }
    }

    private fun toast(s: String) = Toast.makeText(act, s, Toast.LENGTH_SHORT).show()
}
