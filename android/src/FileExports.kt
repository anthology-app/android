package com.vysp3r.anthology

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONObject

/** User exports are ordinary documents, never the encrypted offline media store. */
class FileExports(private val activity: MainActivity) {
    private var callback: ((Any?,String?) -> Unit)? = null
    private var pending: JSONObject? = null
    private var target: Uri? = null
    private var output: java.io.OutputStream? = null
    private var job = ""
    private var expected = 0L
    private var written = 0L
    private var index = 0
    private var progress: AlertDialog? = null
    private val prefs get() = NativeSecurity.prefs(activity)
    init {
        // Process-death cleanup is restricted to the one document we created.
        prefs.getString("export-partial",null)?.let { uri ->
            try { DocumentsContract.deleteDocument(activity.contentResolver, Uri.parse(uri)); prefs.edit().remove("export-partial").apply() } catch (_: Exception) { /* Retry after SD reinsertion on next launch. */ }
        }
    }
    fun begin(args: JSONObject, done: (Any?,String?) -> Unit) {
        if (callback != null || output != null) { done(null,"Another file download is in progress."); return }
        val size = args.optLong("size",-1)
        if (size !in 0..(512L*1024*1024)) { done(null,"File size is unknown or exceeds the 512 MB export limit."); return }
        pending = args; callback = done
        val name = cleanName(args.optString("name","download"))
        NativeDialogs.dialog(activity).setTitle("Save file?").setMessage("Save $name (${size / 1024} KB) as an ordinary file? Other apps with access to the chosen folder can read it.")
            .setNegativeButton("Cancel") { _, _ -> cancel() }.setOnCancelListener { cancel() }
            .setPositiveButton("Choose / save") { _, _ ->
                val tree = prefs.getString("export-tree",null)
                if (tree == null) try { activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mime(args)).putExtra(Intent.EXTRA_TITLE,name).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION),0x4760) } catch(_:android.content.ActivityNotFoundException) { cancel("This phone has no file-save picker. Use a browser to save ordinary files; managed offline media can use app storage.") }
                else try {
                    val root = Uri.parse(tree)
                    val parent = DocumentsContract.buildDocumentUriUsingTree(root, DocumentsContract.getTreeDocumentId(root))
                    val names = mutableSetOf<String>()
                    activity.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(root,DocumentsContract.getTreeDocumentId(root)),arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use { cursor -> while (cursor.moveToNext()) { names.add(cursor.getString(0)); if (names.size > 10000) throw java.io.IOException() } }
                    var chosen = name; var suffix = 1
                    while (chosen in names) { chosen = "${suffix++}-$name"; if (suffix > 10000) throw java.io.IOException() }
                    open(DocumentsContract.createDocument(activity.contentResolver,parent,mime(args),chosen) ?: throw java.io.IOException())
                } catch (_: Exception) { cancel("The folder is unavailable, read-only or full. Reinsert the SD card or choose a folder again.") }
            }.show()
    }
    private fun cleanName(value: String) = value.replace(Regex("[\\p{Cntrl}/\\\\:*?\"<>|]"),"_").trim().trim('.').take(160).ifBlank { "download" }
    private fun mime(args: JSONObject) = args.optString("mime").takeIf { it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+")) } ?: "application/octet-stream"
    @android.annotation.SuppressLint("WrongConstant") // Persisted flags are masked to READ/WRITE only.
    fun result(request: Int, result: Int, data: Intent?): Boolean {
        if (request !in listOf(0x4760,0x4761)) return false
        if (result != android.app.Activity.RESULT_OK || data?.data == null) { if (request == 0x4760) cancel(); return true }
        val uri = data.data!!
        try {
            if (request == 0x4761) {
                activity.contentResolver.takePersistableUriPermission(uri, data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                prefs.edit().putString("export-tree",uri.toString()).apply()
            } else open(uri)
        } catch (_: Exception) { cancel("Folder access was denied. Choose a writable destination and retry.") }
        return true
    }
    private fun open(uri: Uri) {
        target = uri
        prefs.edit().putString("export-partial",uri.toString()).commit()
        output = activity.contentResolver.openOutputStream(uri,"wt") ?: throw java.io.IOException()
        expected = pending!!.getLong("size"); written = 0; index = 0; job = java.util.UUID.randomUUID().toString()
        progress = NativeDialogs.dialog(activity).setTitle("Saving file").setMessage("0%")
            .setNegativeButton("Cancel") { _, _ -> cancel() }.setOnCancelListener { cancel() }.show()
        callback?.invoke(JSONObject().put("job",job),null); callback = null
    }
    @Synchronized fun chunk(args: JSONObject): JSONObject {
        require(args.getString("job") == job && job.isNotEmpty() && args.getInt("index") == index)
        val encoded = args.getString("data"); require(encoded.length <= 87384)
        val bytes = android.util.Base64.decode(encoded,android.util.Base64.NO_WRAP)
        require(bytes.isNotEmpty() && bytes.size <= 65536 && written + bytes.size <= expected)
        (output ?: throw java.io.IOException()).write(bytes)
        written += bytes.size; index++
        activity.runOnUiThread { progress?.setMessage("${if (expected == 0L) 100 else written * 100 / expected}% · Cancel removes the partial file") }
        return JSONObject().put("written",written)
    }
    @Synchronized fun complete(args: JSONObject): JSONObject {
        require(args.getString("job") == job && job.isNotEmpty() && written == expected)
        output!!.flush(); output!!.close(); output = null; target = null; job = ""
        prefs.edit().remove("export-partial").commit()
        progress?.dismiss(); progress = null; pending = null
        return JSONObject().put("saved",true)
    }
    @Synchronized fun cancel(message: String = "Download cancelled.") {
        try { output?.close() } catch (_: Exception) {}
        output = null; job = ""
        target?.let { try { DocumentsContract.deleteDocument(activity.contentResolver,it); prefs.edit().remove("export-partial").commit() } catch (_: Exception) {} }
        target = null
        activity.runOnUiThread { progress?.dismiss(); progress = null; callback?.invoke(null,message); callback = null; pending = null }
    }
}
