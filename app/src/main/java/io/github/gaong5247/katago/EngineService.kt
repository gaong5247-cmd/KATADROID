package io.github.gaong5247.katago

import android.app.Service
import android.content.Intent
import android.os.Debug
import android.os.IBinder
import android.os.Process
import java.io.File
import org.json.JSONObject

class EngineService : Service() {
    private val engines = mutableMapOf<Long, NativeEngine>()
    private var nextHandle = 1L
    private var destroyed = false

    private val api = object : IEngineService.Stub() {
        override fun open(backend: String, path: String, seed: Long): Long {
            val engine = try {
                NativeEngine(Backend.valueOf(backend), File(path), File(cacheDir, "kata"),
                    seed, applicationInfo.nativeLibraryDir)
            } catch (error: LinkageError) {
                throw IllegalStateException(error.message ?: "Native backend unavailable")
            }
            return synchronized(engines) {
                if (destroyed) {
                    engine.close()
                    throw IllegalStateException("Engine service stopped")
                }
                val handle = nextHandle++
                engines[handle] = engine
                handle
            }
        }

        override fun execute(handle: Long, request: String): String {
            val engine = synchronized(engines) { engines[handle] }
                ?: throw IllegalStateException("Engine session closed")
            return engine.call(JSONObject(request)).toString()
        }

        override fun cancel(handle: Long, generation: Long) {
            synchronized(engines) { engines[handle] }?.cancel(generation)
        }

        override fun release(handle: Long) {
            synchronized(engines) { engines.remove(handle) }?.close()
        }

        override fun releaseAsync(handle: Long) = release(handle)

        override fun stats() = longArrayOf(Debug.getPss(), Process.getElapsedCpuTime())
    }

    override fun onBind(intent: Intent): IBinder = api

    override fun onDestroy() {
        val sessions = synchronized(engines) {
            destroyed = true
            engines.values.toList().also { engines.clear() }
        }
        sessions.forEach { it.close() }
        super.onDestroy()
    }
}
