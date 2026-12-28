package com.flitio.storage

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/**
 * The persisted server port behind issue #49 — what [ServerEngine] needs without `SharedPreferences`: saved port first, fresh range
 * candidate for a busy-port retry, the bound port to persist.
 */
interface ServerPortStore {
    /** The saved port — the first one a start tries (random in range on first access). */
    val serverPort: Int

    /** The next random port from the range — a busy-port retry candidate, not saved. */
    fun nextCandidatePort(): Int

    /** Persist the port that actually bound, so the next start reuses it. */
    fun saveServerPort(port: Int)
}

class AppIdManager(
    context: Context,
) : ServerPortStore {
    companion object {
        private const val PREFS_NAME = "app_id"
        private const val KEY_APP_ID = "app_id"
        private const val KEY_SERVER_PORT = "server_port"
        private const val APP_ID_LENGTH = 4
        private val CHARSET = ('a'..'z') + ('0'..'9')

        /** Issue #49: the range the random port is drawn from (owner decision, 2026-12-17). */
        const val PORT_MIN = 20_000
        const val PORT_MAX = 40_000
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val random = SecureRandom()
    private val lock = Any()

    @Volatile private var cachedId: String? = null

    @Volatile private var cachedPort: Int? = null

    init {
        ensureIdInitialized()
    }

    /**
     * Ensures an ID and a port exist (double-checked locking). A missing port (fresh install/upgrade, owner decision 2026-12-18) gets
     * a fresh random one (#49); an existing port is never touched — the address stays stable across launches.
     */
    private fun ensureIdInitialized() {
        synchronized(lock) {
            if (prefs.getString(KEY_APP_ID, null) == null) {
                generateNewIdAndCache()
            }
            if (prefs.getInt(KEY_SERVER_PORT, -1) == -1) {
                generateNewPortAndCache()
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
     * Generates a new ID and saves it (atomic under the lock); the port regenerates with it (#49, owner «менять при сбросе ID») —
     * the address `flitio-<id>.local:<port>` changes as a whole, as the «Сбросить ID» dialog promises.
     */
    fun generateNewId(): String =
        synchronized(lock) {
            val newId = generateNewIdAndCache()
            generateNewPortAndCache()
            newId
        }

    /**
     * Resets the ID (and, per issue #49, the server port) to new random values.
     * Should be called on ID conflict.
     */
    fun resetId(): String = generateNewId()

    /**
     * The saved server port (issue #49): random in [PORT_MIN]..[PORT_MAX] on
     * first access, then stable across launches until a reset regenerates it.
     */
    override val serverPort: Int
        get() =
            synchronized(lock) {
                cachedPort
                    ?: prefs
                        .getInt(KEY_SERVER_PORT, -1)
                        .takeIf { it != -1 }
                        ?.also { cachedPort = it }
                        ?: generateNewPortAndCache()
            }

    /**
     * The next random port from [PORT_MIN]..[PORT_MAX] for a busy-port retry
     * (issue #49). Not persisted — only the bound port is saved.
     */
    override fun nextCandidatePort(): Int = randomPort()

    /** Persist the port the engine actually bound (issue #49). */
    override fun saveServerPort(port: Int) {
        synchronized(lock) {
            prefs.edit().putInt(KEY_SERVER_PORT, port).commit()
            cachedPort = port
        }
    }

    /** Must be called under [lock]. */
    private fun generateNewPortAndCache(): Int {
        val newPort = randomPort()
        prefs.edit().putInt(KEY_SERVER_PORT, newPort).commit()
        cachedPort = newPort
        return newPort
    }

    private fun randomPort(): Int = PORT_MIN + random.nextInt(PORT_MAX - PORT_MIN + 1)

    /**
     * Returns the host name: flitio-<id>.local
     */
    val hostName: String
        get() = "flitio-$idValue.local"
}
