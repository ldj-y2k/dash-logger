package com.dashlogger.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileInputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Follows the CSV file GPSLogger is writing, in a folder you picked. Read-only. */
class GpsFeed private constructor(private val context: Context) {
    private val store = Store.get(context)
    private val io = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val read = HashMap<String, Long>()
    private val prefs = context.getSharedPreferences(WatchService.PREFS, Context.MODE_PRIVATE)

    /** When GPSLogger last wrote something. */
    @Volatile var lastWrite = 0L; private set
    @Volatile var problem: String? = null; private set

    val folder: Uri? get() = prefs.getString(FOLDER, null)?.let { Uri.parse(it) }

    fun connect(tree: Uri) {
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putString(FOLDER, tree.toString()).apply()
        lastWrite = 0; problem = null
    }

    private class Entry(val name: String, val id: String, val modified: Long)

    /** Reads whatever is new, then calls [done] on a background thread. */
    fun poll(done: () -> Unit) {
        val tree = folder ?: return
        if (!busy.compareAndSet(false, true)) { done(); return }
        io.execute {
            try {
                val all = list(tree)
                val files = all.filter { !AreaMap.isMap(it.name) }
                all.filter { AreaMap.isMap(it.name) }.maxByOrNull { it.modified }?.let { if (read[it.name] != it.modified) { map(tree, it); read[it.name] = it.modified } }
                problem = if (files.isEmpty()) "No CSV files in that folder" else null
                val oldest = store.gpsNeededFrom()
                for (f in files.sortedBy { it.modified }) if (f.modified >= oldest && read[f.name] != f.modified) {
                    read(tree, f)
                    // A file still being written is read again even if its time has not moved.
                    if (System.currentTimeMillis() - f.modified > 600_000) read[f.name] = f.modified
                }
                files.maxOfOrNull { it.modified }?.let { if (it > lastWrite) lastWrite = it }
            } catch (e: Exception) {
                android.util.Log.e("DashLogger", "gps read failed", e)
                val text = e.toString().take(160)
                if (text != problem) store.health(System.currentTimeMillis(), "gps_read_failed", text)
                problem = "Can't read the folder: $text"
            } finally { busy.set(false) }
            done()
        }
    }

    private fun list(tree: Uri): List<Entry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<Entry>()
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        val c = context.contentResolver.query(children, cols, null, null, null) ?: throw java.io.IOException("The folder did not open")
        c.use { while (it.moveToNext()) { val n = it.getString(0) ?: continue; if (n.endsWith(".csv", true)) out.add(Entry(n, it.getString(1), it.getLong(2))) } }
        return out
    }

    private fun map(tree: Uri, f: Entry) {
        val text = context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, f.id))?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return
        val found = store.setMap(text)
        store.health(System.currentTimeMillis(), if (found) "map_loaded" else "map_not_readable", store.map?.summary ?: f.name)
    }

    private fun read(tree: Uri, f: Entry) {
        val pfd = context.contentResolver.openFileDescriptor(DocumentsContract.buildDocumentUriUsingTree(tree, f.id), "r") ?: return
        pfd.use {
            FileInputStream(it.fileDescriptor).channel.use { ch ->
                val (place, header) = store.gpsPlace(f.name)
                Tail.follow(ch, place, header) { points, next, head ->
                    store.addPoints(points, f.name, next, head, System.currentTimeMillis())
                    if (points.isNotEmpty()) lastWrite = Math.max(lastWrite, points.maxOf { p -> p.ms })
                }
            }
        }
    }

    companion object {
        const val FOLDER = "gps_folder"
        const val APP = "com.mendhak.gpslogger"
        @Volatile private var one: GpsFeed? = null
        fun get(c: Context): GpsFeed = one ?: synchronized(this) { one ?: GpsFeed(c.applicationContext).also { one = it } }

        /** The folder GPSLogger says it saves to, or null if it won't say. */
        fun savedTo(c: Context): String? = try {
            c.contentResolver.query(Uri.parse("content://$APP/gpslogger_folder"), null, null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }?.takeIf { it.startsWith("/") }
        } catch (e: Exception) { android.util.Log.w("DashLogger", "GPSLogger did not answer", e); null }

        /** Android never lets one app open these folders of another. */
        fun offLimits(path: String): Boolean {
            val p = path.trimEnd('/')
            return p.contains("/Android/data") || p.contains("/Android/obb") || p.startsWith("/data/") ||
                p == "/storage/emulated/0" || p == "/sdcard" || p.endsWith("/0/Download")
        }
    }
}
