package com.flitio.storage

/**
 * Filename sanitization and collision resolution (issue #28 §4) — extracted
 * from `FileRepository` so the rules are unit-testable on their own
 * ([FileNamesTest]) and the facade stays small.
 *
 * The sanitized name is the *user-visible* part of the disk name
 * `<id>__<sanitized-name>` (spec #4): callers pass a `maxLength` that already
 * accounts for the id prefix and a possible collision suffix.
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
     * Validate and sanitize the folder path of an upload (`dir` field, issue
     * #44): '' stays '' (root), segments are sanitized like file names, and
     * anything that could escape `Download/flitio/` or overflow the filesystem
     * is rejected with a code — [FileErrorCode.INVALID_PATH] for traversal /
     * absolute paths, [FileErrorCode.PATH_TOO_LONG] for depth or length.
     *
     * Idempotent: sanitizing an already sanitized path changes nothing, so
     * callers may defend themselves by calling it again (FileSaver does).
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
     * Insert " (n)" before the file extension: "report.pdf" → "report(1).pdf"
     * (no space before the suffix — owner decision, issue #44).
     * The extension is the part after the *last* dot (same rule as [sanitize]),
     * so the counter goes before ".gz", not before ".tar.gz".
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
     * Find a free display name: [baseName] when nothing claims it, otherwise
     * "(1)", "(2)"… up to 999 attempts; throws
     * [FileRepository.FileSaveException.InvalidFileName] when every candidate
     * is taken (spec #4 — never silently overwrite).
     *
     * @param isTaken answers whether a candidate is already in use; owned by
     *   the caller because only it knows the metadata and the live store rows.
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
