package com.dconnect.storage

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

class AppIdManager(
    context: Context,
) {
    companion object {
        private const val PREFS_NAME = "app_id"
        private const val KEY_APP_ID = "app_id"
        private const val APP_ID_LENGTH = 4
        private val CHARSET = ('a'..'z') + ('0'..'9')
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val random = SecureRandom()
    private val lock = Any()

    init {
        ensureIdInitialized()
    }

    /**
     * Ensures that an ID is initialized in SharedPreferences.
     * Thread-safe initialization using double-checked locking.
     */
    private fun ensureIdInitialized() {
        synchronized(lock) {
            if (prefs.getString(KEY_APP_ID, null) == null) {
                generateNewId()
            }
        }
    }

    /**
     * Returns the current ID. If no ID exists, generates one.
     * Thread-safe with lazy initialization.
     */
    val idValue: String
        get() {
            var currentId: String? = null
            synchronized(lock) {
                currentId = prefs.getString(KEY_APP_ID, null)
                if (currentId == null) {
                    currentId = generateNewId()
                }
            }
            return currentId ?: throw IllegalStateException("Failed to initialize ID")
        }

    /**
     * Generates a new random ID and saves it to SharedPreferences.
     * Returns the new ID.
     */
    fun generateNewId(): String {
        val newId =
            buildString {
                repeat(APP_ID_LENGTH) {
                    append(CHARSET[random.nextInt(CHARSET.size)])
                }
            }
        synchronized(lock) {
            prefs.edit().putString(KEY_APP_ID, newId).apply()
        }
        return newId
    }

    /**
     * Resets the ID to a new random value. Should be called on ID conflict.
     */
    fun resetId(): String = generateNewId()

    /**
     * Returns the host name: dconnect-<id>.local
     */
    val hostName: String
        get() = "dconnect-$idValue.local"
}
