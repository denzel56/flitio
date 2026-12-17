package com.flitio.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #28 §4: filename sanitization and collision resolution live in their
 * own unit (extracted from the 705-line `FileRepository`), so these rules are
 * testable without Robolectric, MediaStore or SharedPreferences. The old tests
 * through `FileRepository.sanitizeFileName`/`withSuffix` stay as a check that
 * the facade delegates 1:1.
 */
class FileNamesTest {
    @Test
    fun `sanitize keeps unicode and the extension`() {
        assertEquals("отчёт за 2024.pdf", FileNames.sanitize("отчёт за 2024.pdf"))
    }

    @Test
    fun `sanitize strips path separators and forbidden characters`() {
        assertEquals(".._.._etc_passwd", FileNames.sanitize("../../etc/passwd"))
        assertEquals("a_b_c.txt", FileNames.sanitize("a/b\\c.txt"))
        assertEquals("file_.txt", FileNames.sanitize("file?.txt"))
        assertEquals("a_b___c__d_e_f.txt", FileNames.sanitize("a<b>:\"c\"|d?e*f.txt"))
    }

    @Test
    fun `sanitize falls back for blank input`() {
        assertEquals("unnamed_file", FileNames.sanitize(""))
        assertEquals("unnamed_file", FileNames.sanitize("   "))
        // Every forbidden char becomes one "_" (no collapsing) — pre-split behavior.
        assertEquals("___", FileNames.sanitize("***"))
    }

    @Test
    fun `sanitize honors maxLength and still keeps the extension`() {
        val sanitized = FileNames.sanitize("a".repeat(300) + ".txt", 217)
        assertTrue(sanitized.length <= 217)
        assertTrue(sanitized.endsWith(".txt"))
    }

    @Test
    fun `withSuffix inserts the counter before the last extension without a space`() {
        // No space before the suffix — owner decision (issue #44)
        assertEquals("report(1).pdf", FileNames.withSuffix("report.pdf", 1))
        // Extension = the part after the LAST dot (same rule as sanitize)
        assertEquals("archive.tar(2).gz", FileNames.withSuffix("archive.tar.gz", 2))
        assertEquals("README(3)", FileNames.withSuffix("README", 3))
    }

    @Test
    fun `unique returns the base name when nothing claims it`() {
        assertEquals("free.txt", FileNames.unique("free.txt") { false })
    }

    @Test
    fun `unique walks the counter until a free slot appears`() {
        val taken = setOf("dup.txt", "dup(1).txt", "dup(2).txt")
        assertEquals("dup(3).txt", FileNames.unique("dup.txt") { candidate -> candidate in taken })
    }

    @Test
    fun `unique gives up after 999 collisions with a code, not text`() {
        val exception =
            assertThrows(FileRepository.FileSaveException.InvalidFileName::class.java) {
                FileNames.unique("a.txt") { true }
            }
        assertEquals(FileErrorCode.INVALID_FILE_NAME, exception.code)
    }

    // ------------------------------------------------- dir paths (issue #44)

    @Test
    fun `sanitizeDirPath keeps an empty path as the root`() {
        assertEquals("", FileNames.sanitizeDirPath(""))
    }

    @Test
    fun `sanitizeDirPath keeps a valid nested path`() {
        assertEquals("Аудиокниги/Книга 1", FileNames.sanitizeDirPath("Аудиокниги/Книга 1"))
        assertEquals("a/b/c/d/e/f/g/h", FileNames.sanitizeDirPath("a/b/c/d/e/f/g/h"))
    }

    @Test
    fun `sanitizeDirPath sanitizes each segment like a file name`() {
        assertEquals("Книга_1/01.mp3", FileNames.sanitizeDirPath("Книга:1/01.mp3"))
        assertEquals("a_b/c_d", FileNames.sanitizeDirPath("a?b/c*d"))
    }

    @Test
    fun `sanitizeDirPath is idempotent`() {
        val once = FileNames.sanitizeDirPath("Книга:1/01.mp3")
        assertEquals(once, FileNames.sanitizeDirPath(once))
    }

    @Test
    fun `sanitizeDirPath rejects traversal and absolute paths`() {
        val traversal = listOf("../etc", "a/../b", "a/./b", "a//b", "..", "/abs", "a\\b", "C:/x", "c:win")
        for (path in traversal) {
            val exception =
                assertThrows(FileRepository.FileSaveException.InvalidPath::class.java) {
                    FileNames.sanitizeDirPath(path)
                }
            assertEquals(FileErrorCode.INVALID_PATH, exception.code)
        }
    }

    @Test
    fun `sanitizeDirPath rejects more than eight levels`() {
        val ok = (1..8).joinToString("/") { "d$it" }
        assertEquals(ok, FileNames.sanitizeDirPath(ok))

        val tooDeep = (1..9).joinToString("/") { "d$it" }
        val exception =
            assertThrows(FileRepository.FileSaveException.PathTooLong::class.java) {
                FileNames.sanitizeDirPath(tooDeep)
            }
        assertEquals(FileErrorCode.PATH_TOO_LONG, exception.code)
    }

    @Test
    fun `sanitizeDirPath rejects an over-long path`() {
        val longPath = (1..6).joinToString("/") { "d".repeat(100) }
        assertTrue(longPath.length > FileNames.MAX_DIR_LENGTH)
        val exception =
            assertThrows(FileRepository.FileSaveException.PathTooLong::class.java) {
                FileNames.sanitizeDirPath(longPath)
            }
        assertEquals(FileErrorCode.PATH_TOO_LONG, exception.code)
    }
}
