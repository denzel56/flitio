package com.flitio.storage

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * In-memory [FileStorage] for unit tests: no Robolectric shadow MediaStore. Rows use the same URI shape as production (`content://media/external/downloads/<id>`) so [FileRepository.getFileUri] works unchanged; PR #21 scenarios:
 * [callLog] journal, [deleteExternally], [contentOf] (a collision never overwrote the first upload).
 */
class FakeFileStorage : FileStorage {
    private class Entry(
        val displayName: String,
        val relativePath: String,
        var size: Long,
        var pending: Boolean,
        var content: ByteArray = ByteArray(0),
    )

    private val entries = LinkedHashMap<Long, Entry>()
    private var nextId = 1L
    private val registeredInputs = HashMap<Uri, () -> InputStream>()

    /** Ordered journal of storage operations. */
    val callLog = mutableListOf<String>()

    /** When true, [existingIdsInDirectory] returns null — simulated query failure. */
    var failQueries = false

    /**
     * When set, every write into an opened output stream fails with it — lets the upload handler map a failed write (e.g. ENOSPC)
     * without a real disk. Storage methods are synchronized: the parallel-upload test drives several streams at once.
     */
    @Volatile
    var writeException: IOException? = null

    @Synchronized
    override fun insertPending(
        displayName: String,
        relativePath: String,
        size: Long,
    ): FileStorage.StoredFile? {
        callLog.add("insert")
        val id = nextId++
        entries[id] = Entry(displayName, relativePath, size, pending = true)
        return FileStorage.StoredFile(uriFor(id), id)
    }

    @Synchronized
    override fun openOutput(uri: Uri): OutputStream? {
        val id = idOf(uri) ?: return null
        return object : ByteArrayOutputStream() {
            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                writeException?.let { throw it }
                super.write(b, off, len)
            }

            override fun close() {
                super.close()
                val bytes = toByteArray()
                if (bytes.isNotEmpty()) {
                    synchronized(this@FakeFileStorage) {
                        callLog.add("write")
                        entries[id]?.content = bytes
                    }
                }
            }
        }
    }

    @Synchronized
    override fun openInput(uri: Uri): InputStream? {
        registeredInputs[uri]?.let { return it() }
        val id = idOf(uri) ?: return null
        val content = entries[id]?.content ?: return null
        return ByteArrayInputStream(content)
    }

    @Synchronized
    override fun markComplete(
        uri: Uri,
        size: Long,
    ) {
        callLog.add("markComplete")
        entries[idOf(uri)]?.let {
            it.pending = false
            it.size = size
        }
    }

    @Synchronized
    override fun delete(uri: Uri) {
        callLog.add("delete")
        idOf(uri)?.let { entries.remove(it) }
    }

    @Synchronized
    override fun existingIdsInDirectory(relativePathPattern: String): Set<Long>? {
        if (failQueries) return null
        val prefix = relativePathPattern.removeSuffix("%")
        return entries.filterValues { it.relativePath.startsWith(prefix) }.keys.toSet()
    }

    @Synchronized
    override fun existingDisplayNamesInDirectory(relativePath: String): Set<String>? {
        if (failQueries) return null
        // Exact folder, trailing "/" tolerated — same rule as the production impl (issue #99).
        val wanted = relativePath.trimEnd('/')
        return entries
            .filterValues { it.relativePath.trimEnd('/') == wanted }
            .values
            .map { it.displayName }
            .toSet()
    }

    // ---------------------------------------------------------------- test helpers

    /**
     * Seed a file the app does not know about — created in a file manager or dropped in from a PC:
     * a real store row with **no** metadata record (issue #99's foreign-name case). Not journaled
     * in [callLog], it is setup, not an operation.
     */
    @Synchronized
    fun addForeignFile(
        displayName: String,
        relativePath: String,
        content: ByteArray = ByteArray(0),
    ): Uri {
        val id = nextId++
        entries[id] = Entry(displayName, relativePath, content.size.toLong(), pending = false, content)
        return uriFor(id)
    }

    /** Provide the content of an external source URI (e.g. an OpenDocument result). */
    @Synchronized
    fun registerInput(
        uri: Uri,
        stream: () -> InputStream,
    ) {
        registeredInputs[uri] = stream
    }

    /** Simulate the user deleting the file in a file manager: row gone, nothing logged. */
    @Synchronized
    fun deleteExternally(uri: Uri) {
        idOf(uri)?.let { entries.remove(it) }
    }

    @Synchronized
    fun exists(uri: Uri): Boolean = idOf(uri)?.let { entries.containsKey(it) } == true

    @Synchronized
    fun isPending(uri: Uri): Boolean = entries[idOf(uri)]?.pending == true

    @Synchronized
    fun displayName(uri: Uri): String? = entries[idOf(uri)]?.displayName

    @Synchronized
    fun relativePath(uri: Uri): String? = entries[idOf(uri)]?.relativePath

    @Synchronized
    fun size(uri: Uri): Long? = entries[idOf(uri)]?.size

    @Synchronized
    fun contentOf(uri: Uri): ByteArray? = entries[idOf(uri)]?.content

    @Synchronized
    fun allIds(): Set<Long> = entries.keys.toSet()

    private fun uriFor(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)

    private fun idOf(uri: Uri): Long? =
        try {
            ContentUris.parseId(uri)
        } catch (e: Exception) {
            null
        }
}
