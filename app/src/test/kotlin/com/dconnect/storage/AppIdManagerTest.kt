package com.dconnect.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AppIdManagerTest {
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
        val context = ApplicationProvider.getApplicationContext()
        // Clear preferences before test to ensure clean state
        context
            .getSharedPreferences("app_id", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()

        val manager1 = AppIdManager(context)
        val id = manager1.idValue

        // Create new instance, should return same ID
        val manager2 = AppIdManager(context)
        assertEquals(id, manager2.idValue)
    }

    @Test
    fun `resetId should generate new ID`() {
        val context = ApplicationProvider.getApplicationContext()
        context
            .getSharedPreferences("app_id", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()

        val manager = AppIdManager(context)
        val originalId = manager.idValue

        val newId = manager.resetId()

        assertNotNull(newId)
        assertTrue(newId != originalId)
        assertEquals(4, newId.length)
    }

    @Test
    fun `id should be thread-safe during concurrent access`() {
        val context = ApplicationProvider.getApplicationContext()
        context
            .getSharedPreferences("app_id", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()

        val manager = AppIdManager(context)
        val latch = CountDownLatch(10)
        val results = mutableListOf<String>()

        repeat(10) {
            Thread {
                try {
                    results.add(manager.idValue)
                } finally {
                    latch.countDown()
                }
            }.start()
        }

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(10, results.size)
        // All results should be the same ID
        assertTrue(results.all { it == results[0] })
    }
}
