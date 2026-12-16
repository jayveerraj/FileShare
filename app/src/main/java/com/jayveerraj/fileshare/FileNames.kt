package com.jayveerraj.fileshare

/** A received file's place under Download/FileShare: optional subfolders (from a shared folder) and a name. */
data class SafePath(val folders: List<String>, val name: String) {
    val relativeDirectory: String get() = folders.joinToString("") { "$it/" }
}

object FileNames {
    private const val MAX_SEGMENT = 120
    private const val MAX_DEPTH = 8

    /** Senders may include folders ("Photos/2024/a.jpg"); anything that could leave the target folder is dropped. */
    fun sanitize(fileName: String): SafePath {
        val segments = fileName.split('/', '\\')
            .map(::cleanSegment)
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        val name = segments.lastOrNull() ?: "file"
        return SafePath(segments.dropLast(1).take(MAX_DEPTH), name)
    }

    private fun cleanSegment(segment: String): String {
        val cleaned = buildString {
            for (c in segment) {
                append(if (c < ' ' || c == '\u007F' || c in "<>:\"|?*") '_' else c)
            }
        }.trim().trimEnd('.').trim()
        if (cleaned == "." || cleaned == "..") return ""
        return shorten(cleaned)
    }

    /** Keeps the extension when a name is too long. */
    private fun shorten(name: String): String {
        if (name.length <= MAX_SEGMENT) return name
        val dot = name.lastIndexOf('.')
        val extension = if (dot > 0 && name.length - dot <= 16) name.substring(dot) else ""
        return name.substring(0, MAX_SEGMENT - extension.length) + extension
    }

    /** "movie.mkv" -> "movie (1).mkv", for when a file with the same name exists. */
    fun numbered(name: String, n: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
    }
}
