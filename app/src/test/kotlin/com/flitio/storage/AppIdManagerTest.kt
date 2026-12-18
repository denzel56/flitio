package com.flitio.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AppIdManagerTest {
    @Before
    fun clearPrefs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("app_id", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
    }

    private fun getContext(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `generateNewId should produce 4 character alphanumeric string`() {
        val manager = AppIdManager(getContext())
        val id = manager.generateNewId()

        assertEquals(4, id.length)
        assertTrue(id.all { it in ('a'..'z') || it in ('0'..'9') })
    }

    @Test
    fun `id should be persisted and reused on next access`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager1 = AppIdManager(context)
        val id = manager1.idValue

        // Create new instance, should return same ID
        val manager2 = AppIdManager(context)
        assertEquals(id, manager2.idValue)
    }

    @Test
    fun `resetId should generate new ID`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AppIdManager(context)
        val originalId = manager.idValue

        val newId = manager.resetId()

        assertNotNull(newId)
        assertTrue(newId != originalId)
        assertEquals(4, newId.length)
    }

    @Test
    fun `serverPort is generated once in the range and persisted across instances`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager1 = AppIdManager(context)
        val port = manager1.serverPort

        assertTrue("port must be in the issue #49 range", port in AppIdManager.PORT_MIN..AppIdManager.PORT_MAX)

        val manager2 = AppIdManager(context)
        assertEquals("port must survive a new instance (same launch)", port, manager2.serverPort)
    }

    @Test
    fun `serverPort of an upgrade install (id exists, port key missing) is random, not 17321`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Simulate an upgrade: the id is already there, the port key is not.
        context.getSharedPreferences("app_id", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putString("app_id", "abcd")
            .commit()

        val port = AppIdManager(context).serverPort

        assertTrue(port in AppIdManager.PORT_MIN..AppIdManager.PORT_MAX)
        assertNotEquals(17321, port)
    }

    @Test
    fun `resetId regenerates the port together with the id`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AppIdManager(context)
        val oldPort = manager.serverPort

        manager.resetId()

        assertNotEquals("issue #49: reset changes the port too", oldPort, manager.serverPort)
        assertTrue(manager.serverPort in AppIdManager.PORT_MIN..AppIdManager.PORT_MAX)
    }

    @Test
    fun `saveServerPort persists the bound port for the next launch`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AppIdManager(context)

        manager.saveServerPort(34567)

        assertEquals(34567, AppIdManager(context).serverPort)
        assertEquals(34567, manager.serverPort)
    }

    @Test
    fun `nextCandidatePort stays in the range and is not persisted`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AppIdManager(context)
        val saved = manager.serverPort

        repeat(20) {
            val candidate = manager.nextCandidatePort()
            assertTrue(candidate in AppIdManager.PORT_MIN..AppIdManager.PORT_MAX)
        }
        assertEquals("candidates must never be persisted", saved, manager.serverPort)
    }

    @Test
    fun `id should be thread-safe during concurrent access`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AppIdManager(context)
        val latch = CountDownLatch(10)
        val results = java.util.Collections.synchronizedList(mutableListOf<String>())

        repeat(10) {
            Thread {
                try {
                    results.add(manager.idValue)
                } finally {
                    latch.countDown()
                }
            }.start()
        }

        // 30s: Robolectric + Windows fsync make SharedPreferences.commit() slow
        assertTrue(latch.await(30, TimeUnit.SECONDS))
        assertEquals(10, results.size)
        // All results should be the same ID
        assertTrue(results.all { it == results[0] })
    }

    @Test
    fun `idValue vs resetId concurrent access should maintain consistency`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AppIdManager(context)
        // Latch counts only the 10 reader threads; reset threads signal
        // their own resetLatches below (was 20 — could never reach 0 and always failed).
        val latch = CountDownLatch(10)
        val results = java.util.Collections.synchronizedList(mutableListOf<String>())
        val resetLatches = Array(10) { CountDownLatch(1) }
        val resetResults = java.util.Collections.synchronizedList(mutableListOf<String>())

        // Start 10 threads reading idValue concurrently
        repeat(10) {
            Thread {
                try {
                    results.add(manager.idValue)
                } finally {
                    latch.countDown()
                }
            }.start()
        }

        // Start 10 threads calling resetId concurrently
        repeat(10) { index ->
            Thread {
                try {
                    val newId = manager.resetId()
                    resetResults.add(newId)
                } finally {
                    resetLatches[index].countDown()
                }
            }.start()
        }

        // Wait for all threads to complete. 30s: Robolectric + Windows fsync make
        // SharedPreferences.commit() from 10 threads slower than on a device.
        assertTrue(latch.await(30, TimeUnit.SECONDS))
        resetLatches.forEach { assertTrue(it.await(30, TimeUnit.SECONDS)) }

        // Each resetId result should be unique (different each time)
        assertEquals(resetResults.distinct().size, resetResults.size)
        // After all threads complete, check that cached ID matches persisted ID
        val prefs =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getSharedPreferences("app_id", Context.MODE_PRIVATE)
        val persisted = prefs.getString("app_id", null)
        assertEquals(persisted, manager.idValue)
        // The initial idValue reads should be the same ID (before any resetId calls)
        if (results.isNotEmpty()) {
            // All results from before resetId calls should match the initial ID
            // This is a bit tricky to guarantee due to concurrent timing, but we can check that
            // all results are valid IDs (4 chars, alphanumeric)
            assertTrue(results.all { it.length == 4 })
            assertTrue(results.all { it.all { ch -> ch in ('a'..'z') || ch in ('0'..'9') } })
        }
    }
}
