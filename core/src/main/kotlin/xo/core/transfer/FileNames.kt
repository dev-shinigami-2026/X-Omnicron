package xo.core.transfer

/**
 * Turns names chosen by another device into names that are safe to create here.
 * A received name can never escape the destination folder, hide as a device name,
 * or contain characters Windows or Android refuse.
 */
object FileNames {
    private val reserved = setOf(
        "con", "prn", "aux", "nul",
        "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
        "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
    )
    private const val MAX_NAME = 200

    /** One path component (a file or folder name). Never empty, never "." or "..". */
    fun safeName(raw: String): String {
        var n = raw.map { c ->
            when {
                c.code < 32 || c == '\u007f' -> '_'
                c in "<>:\"/\\|?*" -> '_'
                else -> c
            }
        }.joinToString("")
        n = n.trim().trimEnd('.', ' ')
        if (n.isEmpty() || n == "." || n == "..") n = "file"
        val base = n.substringBefore('.').lowercase()
        if (base in reserved) n = "_$n"
        if (n.length > MAX_NAME) {
            val ext = n.substringAfterLast('.', "").take(16)
            n = if (ext.isNotEmpty() && ext.length < n.length) n.take(MAX_NAME - ext.length - 1) + "." + ext else n.take(MAX_NAME)
        }
        return n
    }

    /** A relative path ('/' or '\' separated) with every component made safe; ".." is dropped. */
    fun safeRelativePath(raw: String): String {
        val parts = raw.replace('\\', '/').split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map(::safeName)
        return if (parts.isEmpty()) "file" else parts.joinToString("/")
    }

    /** "name.ext" -> "name (n).ext"; "name" -> "name (n)". */
    fun numbered(name: String, n: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
    }
}
