package com.flitio.storage

/**
 * Filename sanitization and collision resolution (#28 §4) — extracted from `FileRepository` for unit tests ([FileNamesTest]).
 * The sanitized name is the user-visible part of `<id>__<sanitized-name>` (spec #4); `maxLength` accounts for prefix + suffix.
 */
internal object FileNames {
    const val MAX_FILENAME_LENGTH = 255

    /** `"<id>" + DISK_NAME_PREFIX + "<name>"` — the on-disk name shape (spec #4). */
    const val DISK_NAME_PREFIX = "__"

    /** Room for the " (999)" collision suffix inside [MAX_FILENAME_LENGTH]. */
    const val SUFFIX_RESERVE = 8

    /** Fallback name for a blank or degenerate input. */
    const val UNNAMED = "unnamed_file"

    /** Max nesting of the `dir` field of `POST /upload` (issue #44). */
    const val MAX_DIR_DEPTH = 8

    /** Max length of the whole `dir` field, in characters (issue #44). */
    const val MAX_DIR_LENGTH = 512

    /** Max length of one directory segment after sanitization (issue #44). */
    const val MAX_DIR_SEGMENT_LENGTH = 100

    /** Windows drive-letter prefix ("C:…") — an absolute path, rejected. */
    private val DRIVE_LETTER = Regex("""^[A-Za-z]:""")

    /**
     * Remove invalid characters, limit length, prevent directory traversal —
     * preserving the extension and Unicode (issue #28 §4).
     */
    fun sanitize(
        originalName: String,
        maxLength: Int = MAX_FILENAME_LENGTH,
    ): String {
        if (originalName.isBlank()) {
            return UNNAMED
        }

        // Remove path separators, then invalid characters for the Android filesystem
        val invalidChars = listOf('<', '>', ':', '"', '|', '?', '*', '\n', '\r', '\t')
        val sanitized =
            invalidChars
                .fold(originalName.replace("[/\\\\]".toRegex(), "_")) { name, ch ->
                    name.replace(ch, '_')
                }

        // Ensure filename is not empty and has reasonable length
        val trimmed = sanitized.trim()
        if (trimmed.isEmpty()) {
            return UNNAMED
        }

        // Preserve extension and limit total length
        val nameWithExtension =
            if (trimmed.contains('.')) {
                val lastDotIndex = trimmed.lastIndexOf('.')
                val name = trimmed.substring(0, lastDotIndex)
                val extension = trimmed.substring(lastDotIndex + 1)
                val maxNameLength = maxLength - extension.length - 1
                val namePart = if (maxNameLength > 0) name.take(maxNameLength) else ""
                if (namePart.isNotEmpty() && extension.isNotEmpty()) {
                    "$namePart.$extension"
                } else {
                    UNNAMED
                }
            } else {
                trimmed.take(maxLength)
            }

        return nameWithExtension
    }

    /**
     * Validate and sanitize the upload `dir` field (#44): '' stays '' (root), segments sanitized like file names; traversal or
     * absolute paths → INVALID_PATH, depth/length overflow → PATH_TOO_LONG. Idempotent, so callers may defend by calling again.
     */
    fun sanitizeDirPath(rawPath: String): String {
        if (rawPath.isEmpty()) {
            return ""
        }
        if (rawPath.length > MAX_DIR_LENGTH) {
            throw FileRepository.FileSaveException.PathTooLong()
        }
        // Absolute (POSIX or Windows drive) or containing a backslash — a
        // dropped path is always relative and always '/'-separated.
        if (rawPath.startsWith("/") || rawPath.contains('\\') || DRIVE_LETTER.containsMatchIn(rawPath)) {
            throw FileRepository.FileSaveException.InvalidPath()
        }
        val segments = rawPath.split('/')
        if (segments.size > MAX_DIR_DEPTH) {
            throw FileRepository.FileSaveException.PathTooLong()
        }
        // Empty ("a//b"), "." and ".." segments — no traversal, ever.
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw FileRepository.FileSaveException.InvalidPath()
        }
        return segments.joinToString("/") { segment -> sanitize(segment, MAX_DIR_SEGMENT_LENGTH) }
    }

    /**
     * Insert " (n)" before the extension: "report.pdf" → "report(1).pdf" (no space —
     * owner decision #44); the extension is after the *last* dot (as in [sanitize]).
     */
    fun withSuffix(
        name: String,
        n: Int,
    ): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) {
            "${name.substring(0, dot)}($n)${name.substring(dot)}"
        } else {
            "$name($n)"
        }
    }

    /**
     * Find a free display name: [baseName] when free, else "(1)", "(2)"… up to 999; throws InvalidFileName when all taken (spec #4 —
     * never silently overwrite). [isTaken] is owned by the caller — only it knows metadata and live store rows.
     */
    fun unique(
        baseName: String,
        isTaken: (String) -> Boolean,
    ): String {
        if (!isTaken(baseName)) {
            return baseName
        }

        for (n in 1..999) {
            val candidate = withSuffix(baseName, n)
            if (!isTaken(candidate)) {
                return candidate
            }
        }

        throw FileRepository.FileSaveException.InvalidFileName()
    }
}
