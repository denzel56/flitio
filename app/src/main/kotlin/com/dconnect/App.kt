package com.dconnect

import android.app.Application
import android.util.Log
import com.dconnect.server.ServerEngine
import com.dconnect.server.StaticHandler
import com.dconnect.storage.AppIdManager
import com.dconnect.storage.FileRepository

class App : Application() {
    private val startLock = Any()

    @Volatile private var engine: ServerEngine? = null

    override fun onCreate() {
        super.onCreate()
    }

    /**
     * Starts the HTTP server once per process. Called by [com.dconnect.server.ServerService]
     * (issue #12); #13 adds ServerLifecycle + idle-timer on top.
     * Safe to call repeatedly: an already-running engine is left untouched, and
     * a failed start is logged instead of crashing the app (FR-3b.7).
     */
    fun startServer() {
        synchronized(startLock) {
            if (engine?.isRunning == true) return
            val appIdManager = AppIdManager(this)
            val candidate =
                ServerEngine(
                    appIdManager = appIdManager,
                    repository = FileRepository(this, appIdManager),
                    staticContent = StaticHandler(this),
                )
            try {
                candidate.start()
                engine = candidate
            } catch (e: ServerEngine.ServerStartException) {
                Log.e(TAG, "server start failed: ${e.javaClass.simpleName}", e)
            } catch (e: Exception) {
                Log.e(TAG, "server start failed unexpectedly", e)
            }
        }
    }

    /**
     * Stops the HTTP server and releases the port (issue #12: called from
     * `ServerService.onDestroy()` on a dedicated thread — Ktor's shutdown can
     * block, which would be an ANR on the main thread). Idempotent: stopping an
     * already-stopped engine is a no-op, so a repeated stop is harmless.
     */
    fun stopServer() {
        synchronized(startLock) {
            engine?.stop()
            engine = null
        }
    }

    companion object {
        private const val TAG = "App"
    }
}
