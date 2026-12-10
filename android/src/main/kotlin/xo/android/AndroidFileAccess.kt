package xo.android

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import xo.core.transfer.FileAccess
import xo.core.transfer.FileNames
import xo.core.transfer.OutgoingFile
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Android storage for transfers.
 *
 * Received files go to Downloads/X Omnicron (MediaStore: no storage permission on Android 10+)
 * or to a folder the user picked (Storage Access Framework). Files to send are content URIs
 * from the system picker; read access is kept so an interrupted transfer can resume later.
 */
class AndroidFileAccess(private val context: Context, storageDir: File) : FileAccess {
    private val cr = context.contentResolver
    private val prefs = context.getSharedPreferences("transfer", Context.MODE_PRIVATE)
    override val partsDir: File = File(storageDir, "parts").apply { mkdirs() }

    /** A folder the user picked, or null for Downloads/X Omnicron. */
    var destinationTree: Uri?
        get() = prefs.getString("tree", null)?.let(Uri::parse)
        set(value) {
            prefs.edit().putString("tree", value?.toString()).apply()
        }

    override fun openSource(source: String, offset: Long): InputStream {
        if (!source.startsWith("content:")) {
            return FileInputStream(File(source)).also { if (offset > 0) it.channel.position(offset) }
        }
        val uri = Uri.parse(source)
        val pfd = try {
            cr.openFileDescriptor(uri, "r")
        } catch (e: Exception) {
            throw IOException("Can no longer read the file (${e.message})")
        } ?: throw IOException("Can no longer read the file")
        val fis = FileInputStream(pfd.fileDescriptor)
        if (offset > 0) fis.channel.position(offset)
        return object : FilterInputStream(fis) {
            override fun close() {
                super.close()
                pfd.close()
            }
        }
    }

    override fun freeSpace(): Long {
        val external = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(Long.MAX_VALUE)
        return minOf(external, partsDir.usableSpace)
    }

    override fun destinationLabel(): String =
        destinationTree?.let { "Chosen folder: ${treeName(it)}" } ?: "Downloads/X Omnicron"

    override fun reserveFolder(name: String): String {
        val safe = FileNames.safeName(name)
        val tree = destinationTree
        if (tree != null) {
            // The provider renames on a clash ("Name (1)"); remember the name it actually used.
            val dir = createDocument(treeRoot(tree), DocumentsContract.Document.MIME_TYPE_DIR, safe)
            return displayName(dir) ?: safe
        }
        val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "X Omnicron")
        var n = 0
        while (true) {
            val candidate = if (n == 0) safe else FileNames.numbered(safe, n)
            if (!File(base, candidate).exists()) return candidate
            n++
        }
    }

    override fun deliver(part: File, folder: String?, relativePath: String): String {
        val rel = FileNames.safeRelativePath(relativePath)
        val dirs = (listOfNotNull(folder) + rel.split('/').dropLast(1))
        val name = rel.substringAfterLast('/')
        val tree = destinationTree
        val saved = when {
            tree != null -> deliverToTree(part, tree, dirs, name)
            Build.VERSION.SDK_INT >= 29 -> deliverToDownloads(part, dirs, name)
            else -> deliverLegacy(part, dirs, name)
        }
        part.delete()
        return saved
    }

    @androidx.annotation.RequiresApi(29) // MediaStore.Downloads; older versions write the file directly.
    private fun deliverToDownloads(part: File, dirs: List<String>, name: String): String {
        val relDir = (listOf(Environment.DIRECTORY_DOWNLOADS, "X Omnicron") + dirs).joinToString("/") + "/"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        // MediaStore never replaces an existing file: a clash is saved as "name (1).ext".
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Downloads refused the file")
        try {
            copy(part, uri)
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            throw IOException("Could not write to Downloads: ${e.message}")
        }
        return relDir + (displayName(uri) ?: name)
    }

    private fun deliverLegacy(part: File, dirs: List<String>, name: String): String {
        var dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "X Omnicron")
        for (d in dirs) dir = File(dir, d)
        dir.mkdirs()
        var out = File(dir, name)
        var n = 0
        while (out.exists()) out = File(dir, FileNames.numbered(name, ++n))
        part.inputStream().use { i -> out.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
        return out.path
    }

    private fun deliverToTree(part: File, tree: Uri, dirs: List<String>, name: String): String {
        var parent = treeRoot(tree)
        for (d in dirs) parent = findChild(parent, d, isDir = true) ?: createDocument(parent, DocumentsContract.Document.MIME_TYPE_DIR, d)
        // Providers rename on a clash instead of overwriting.
        val doc = createDocument(parent, mimeOf(name), name)
        try {
            copy(part, doc)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(cr, doc) }
            throw IOException("Could not write to the chosen folder: ${e.message}")
        }
        return (listOf(treeName(tree)) + dirs + (displayName(doc) ?: name)).joinToString("/")
    }

    private fun copy(part: File, target: Uri) {
        val out = cr.openOutputStream(target, "w") ?: throw IOException("Cannot open destination")
        part.inputStream().use { i -> out.use { o -> i.copyTo(o, 256 * 1024) } }
    }

    private fun treeRoot(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun createDocument(parent: Uri, mime: String, name: String): Uri =
        DocumentsContract.createDocument(cr, parent, mime, name) ?: throw IOException("Could not create $name")

    private fun findChild(parent: Uri, name: String, isDir: Boolean): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        cr.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val dir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                if (c.getString(1) == name && dir == isDir) return DocumentsContract.buildDocumentUriUsingTree(parent, c.getString(0))
            }
        }
        return null
    }

    private fun displayName(uri: Uri): String? = runCatching {
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    private fun treeName(tree: Uri): String = displayName(treeRoot(tree)) ?: "folder"

    private fun mimeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    // ------------------------------------------------------------------ picking files to send

    /** Files picked with the system picker. Keeps read access so a later resume still works. */
    fun describePicked(uris: List<Uri>): List<OutgoingFile> = uris.mapNotNull { uri ->
        runCatching { cr.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val name = c.getString(0) ?: "file"
            val size = if (c.isNull(1)) -1L else c.getLong(1)
            if (size < 0) null else OutgoingFile(path = name, size = size, source = uri.toString())
        }
    }

    /** Every file inside a picked folder, with paths relative to it. Returns (folder name, files). */
    fun describeFolder(tree: Uri): Pair<String, List<OutgoingFile>> {
        runCatching { cr.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val root = treeRoot(tree)
        val out = mutableListOf<OutgoingFile>()
        fun walk(dirDocId: String, prefix: String) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirDocId)
            cr.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                ),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(docId, "$prefix$name/")
                    } else {
                        val size = if (c.isNull(3)) continue else c.getLong(3)
                        out += OutgoingFile("$prefix$name", size, DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString())
                    }
                }
            }
        }
        walk(DocumentsContract.getDocumentId(root), "")
        return treeName(tree) to out
    }
}
