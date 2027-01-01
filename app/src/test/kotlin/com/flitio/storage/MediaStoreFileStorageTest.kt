package com.flitio.storage

import android.content.ContentUris
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Integration checks of the production [FileStorage] against Robolectric's shadow ContentResolver: verifies the exact ContentValues
 * handed to MediaStore. Repository logic itself is covered by [FileRepositoryTest] with [FakeFileStorage].
 */
@RunWith(RobolectricTestRunner::class)
class MediaStoreFileStorageTest {
    private lateinit var context: Context
    private lateinit var storage: MediaStoreFileStorage

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        storage = MediaStoreFileStorage(context)
    }

    @Test
    fun `insertPending passes display name, relative path and IS_PENDING to MediaStore`() {
        val stored = storage.insertPending("ab12__report.pdf", "Download/flitio", 42L)

        assertNotNull(stored)
        val shadowResolver = shadowOf(context.contentResolver)
        assertEquals(1, shadowResolver.insertStatements.size)

        val values = shadowResolver.insertStatements[0].contentValues
        assertEquals("ab12__report.pdf", values.getAsString(MediaStore.Downloads.DISPLAY_NAME))
        assertEquals("Download/flitio", values.getAsString(MediaStore.Downloads.RELATIVE_PATH))
        assertEquals(42L, values.getAsLong(MediaStore.Downloads.SIZE))
        assertEquals(1, values.getAsInteger(MediaStore.Downloads.IS_PENDING))

        // _ID is parsed from the insert URI — no name/size query needed later
        assertEquals(ContentUris.parseId(stored!!.uri), stored.mediaStoreId)
    }

    @Test
    fun `markComplete clears IS_PENDING and records the actual size`() {
        val stored = storage.insertPending("x.bin", "Download/flitio", 1L)!!
        storage.markComplete(stored.uri, 42L)

        val shadowResolver = shadowOf(context.contentResolver)
        assertEquals(1, shadowResolver.updateStatements.size)
        val update = shadowResolver.updateStatements[0]
        assertEquals(0, update.contentValues.getAsInteger(MediaStore.Downloads.IS_PENDING))
        // The insert could only carry an estimate; the streaming write knows the real size
        assertEquals(42L, update.contentValues.getAsLong(MediaStore.Downloads.SIZE))
        assertEquals(stored.uri, update.uri)
    }

    @Test
    fun `delete removes the row through ContentResolver`() {
        val stored = storage.insertPending("y.bin", "Download/flitio", 1L)!!
        storage.delete(stored.uri)

        val shadowResolver = shadowOf(context.contentResolver)
        assertEquals(1, shadowResolver.deleteStatements.size)
        assertEquals(stored.uri, shadowResolver.deleteStatements[0].uri)
    }

    @Test
    fun `existingIdsInDirectory returns empty set when the store has no rows`() {
        // Robolectric 4.18's shadow returns an empty cursor (not null) when no rows
        // are registered — the directory is simply empty. The production null path
        // (query failure → skip the existence filter) is exercised on a device.
        val ids = storage.existingIdsInDirectory("Download/flitio%")
        assertNotNull(ids)
        assertTrue(ids!!.isEmpty())
    }

    @Test
    fun `existingDisplayNamesInDirectory returns empty set when the store has no rows`() {
        // Same shadow behavior as the _IDs query above: no rows registered → an empty cursor,
        // never null — "the folder has no file with that name yet".
        val names = storage.existingDisplayNamesInDirectory(DIRECTORY_RELATIVE_PATH)
        assertNotNull(names)
        assertTrue(names!!.isEmpty())
    }

    @Test
    fun `RELATIVE_PATH primary directory is the real directory name of Environment DOT DIRECTORY_DOWNLOADS`() {
        // Robolectric's shadow never validates RELATIVE_PATH — a wrong primary directory passes silently here and only fails on a
        // real MediaProvider (#34: "Downloads" → 500). Tie the constants to DIRECTORY_DOWNLOADS so a typo fails this test, not the device.
        assertEquals("Download", Environment.DIRECTORY_DOWNLOADS)
        assertEquals("${Environment.DIRECTORY_DOWNLOADS}/flitio", DIRECTORY_RELATIVE_PATH)
        assertEquals("${Environment.DIRECTORY_DOWNLOADS}/flitio%", DIRECTORY_LIKE_PATTERN)
        assertTrue(DIRECTORY_RELATIVE_PATH.startsWith("${Environment.DIRECTORY_DOWNLOADS}/"))
    }
}
