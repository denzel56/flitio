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
     * Starts the HTTP server once per process (issue #11 Q3 — minimal autostart;
     * #12/#13 replace this with ServerService + ServerLifecycle + idle-timer).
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

    companion object {
        private const val TAG = "App"
    }
}
