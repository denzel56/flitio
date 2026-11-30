package com.dconnect.storage

import android.content.ContentUris
import android.content.Context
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
 * Integration checks of the production [FileStorage] against Robolectric's
 * shadow ContentResolver: verifies the exact ContentValues handed to MediaStore.
 * Repository logic itself is covered by [FileRepositoryTest] with [FakeFileStorage].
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
        val stored = storage.insertPending("ab12__report.pdf", "Downloads/dconnect", 42L)

        assertNotNull(stored)
        val shadowResolver = shadowOf(context.contentResolver)
        assertEquals(1, shadowResolver.insertStatements.size)

        val values = shadowResolver.insertStatements[0].contentValues
        assertEquals("ab12__report.pdf", values.getAsString(MediaStore.Downloads.DISPLAY_NAME))
        assertEquals("Downloads/dconnect", values.getAsString(MediaStore.Downloads.RELATIVE_PATH))
        assertEquals(42L, values.getAsLong(MediaStore.Downloads.SIZE))
        assertEquals(1, values.getAsInteger(MediaStore.Downloads.IS_PENDING))

        // _ID is parsed from the insert URI — no name/size query needed later
        assertEquals(ContentUris.parseId(stored!!.uri), stored.mediaStoreId)
    }

    @Test
    fun `markComplete clears IS_PENDING and records the actual size`() {
        val stored = storage.insertPending("x.bin", "Downloads/dconnect", 1L)!!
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
        val stored = storage.insertPending("y.bin", "Downloads/dconnect", 1L)!!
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
        val ids = storage.existingIdsInDirectory("Downloads/dconnect%")
        assertNotNull(ids)
        assertTrue(ids!!.isEmpty())
    }
}
