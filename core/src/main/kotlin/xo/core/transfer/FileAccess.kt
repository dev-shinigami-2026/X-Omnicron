package xo.core.transfer

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Platform file access for transfers. Desktop uses plain files ([LocalFileAccess]); Android
 * reads picked content URIs and saves into Downloads or a folder the user chose.
 */
interface FileAccess {
    /** Opens a file the user picked to send, positioned at [offset]. */
    fun openSource(source: String, offset: Long): InputStream

    /** App-private folder for partly received files (random access, survives restarts). */
    val partsDir: File

    /** Bytes free where received files will be saved. */
    fun freeSpace(): Long

    /** Where received files go, as shown to the user. */
    fun destinationLabel(): String

    /** Picks (and creates) a folder name under the destination that doesn't exist yet. */
    fun reserveFolder(name: String): String

    /**
     * Moves a verified part file into the destination under [folder] (null: directly) at
     * [relativePath]. Never overwrites: a clash gets a " (n)" suffix. Returns where it went.
     */
    fun deliver(part: File, folder: String?, relativePath: String): String
}

/** Plain file-system access (Windows, Linux, macOS, and tests). */
class LocalFileAccess(
    private val destination: () -> File,
    override val partsDir: File,
) : FileAccess {
    init {
        partsDir.mkdirs()
    }

    override fun openSource(source: String, offset: Long): InputStream {
        val f = File(source)
        if (!f.isFile) throw IOException("${f.name} no longer exists")
        return FileInputStream(f).also { s ->
            if (offset > 0) s.channel.position(offset)
        }
    }

    override fun freeSpace(): Long {
        val dest = destination().also { it.mkdirs() }
        return minOf(dest.usableSpace, partsDir.usableSpace)
    }

    override fun destinationLabel(): String = destination().absolutePath

    @Synchronized
    override fun reserveFolder(name: String): String {
        val dest = destination().also { it.mkdirs() }
        val safe = FileNames.safeName(name)
        var n = 0
        while (true) {
            val candidate = if (n == 0) safe else FileNames.numbered(safe, n)
            val dir = File(dest, candidate)
            if (!dir.exists() && dir.mkdirs()) return candidate
            n++
            if (n > 10_000) throw IOException("Could not find a free folder name for $safe")
        }
    }

    @Synchronized
    override fun deliver(part: File, folder: String?, relativePath: String): String {
        val base = if (folder != null) File(destination(), folder) else destination()
        val rel = FileNames.safeRelativePath(relativePath)
        val target = File(base, rel.replace('/', File.separatorChar))
        // Defence in depth: the result must stay inside the destination folder.
        if (!target.canonicalPath.startsWith(base.canonicalPath + File.separator)) {
            throw IOException("Refused unsafe file name \"$relativePath\"")
        }
        target.parentFile.mkdirs()
        var out = target
        var n = 0
        while (out.exists()) {
            n++
            out = File(target.parentFile, FileNames.numbered(target.name, n))
        }
        try {
            Files.move(part.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            // Different drive: copy, then remove the part. Still never replaces an existing file.
            Files.copy(part.toPath(), out.toPath())
            part.delete()
        }
        return out.absolutePath
    }
}
