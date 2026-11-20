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

    val idValue: String
        get() = prefs.getString(KEY_APP_ID, null)?.takeIf { it.length == APP_ID_LENGTH } ?: generateNewId()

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
        prefs.edit().putString(KEY_APP_ID, newId).apply()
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
