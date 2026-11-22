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

    @Volatile private var cachedId: String? = null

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
                generateNewIdAndCache()
            }
        }
    }

    /**
     * Returns the current ID. If no ID exists, generates one.
     * Thread-safe with lazy initialization and in-memory cache.
     */
    val idValue: String
        get() =
            synchronized(lock) {
                cachedId ?: prefs
                    .getString(KEY_APP_ID, null)
                    ?.also { cachedId = it }
                    ?: generateNewIdAndCache()
            }

    /**
     * Generates a new ID and caches it atomically.
     * Must be called under lock.
     */
    private fun generateNewIdAndCache(): String {
        val newId =
            buildString {
                repeat(APP_ID_LENGTH) {
                    append(CHARSET[random.nextInt(CHARSET.size)])
                }
            }
        prefs.edit().putString(KEY_APP_ID, newId).commit()
        cachedId = newId
        return newId
    }

    /**
     * Generates a new random ID and saves it to SharedPreferences.
     * Thread-safe and atomic: generation and writing happen under same lock.
     * Returns the new ID.
     */
    fun generateNewId(): String =
        synchronized(lock) {
            generateNewIdAndCache()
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
