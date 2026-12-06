package com.dconnect.storage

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
     * Insert " (n)" before the file extension: "report.pdf" → "report (1).pdf".
     * The extension is the part after the *last* dot (same rule as [sanitize]),
     * so the counter goes before ".gz", not before ".tar.gz".
     */
    fun withSuffix(
        name: String,
        n: Int,
    ): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) {
            "${name.substring(0, dot)} ($n)${name.substring(dot)}"
        } else {
            "$name ($n)"
        }
    }

    /**
     * Find a free display name: [baseName] when nothing claims it, otherwise
     * " (1)", " (2)"… up to 999 attempts; throws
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
