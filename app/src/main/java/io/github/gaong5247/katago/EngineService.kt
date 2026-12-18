package io.github.gaong5247.katago

import android.app.Service
import android.content.Intent
import android.os.Debug
import android.os.IBinder
import android.os.Process
import java.io.File
import org.json.JSONObject

open class EngineService : Service() {
    protected open val cacheName = "kata"

    private val engineCache by lazy { File(cacheDir, cacheName).apply { mkdirs() } }
    private val engines = mutableMapOf<Long, NativeEngine>()
    private var nextHandle = 1L
    private var destroyed = false
    private var vulkanLogInitialized = false
    @Volatile private var deviceLost = false

    private val api = object : IEngineService.Stub() {
        override fun open(backend: String, path: String, seed: Long): Long {
            val engine = try {
                val choice = Backend.valueOf(backend)
                if (choice == Backend.VULKAN && deviceLost) {
                    throw IllegalStateException(getString(R.string.vulkan_lost))
                }
                if (choice == Backend.VULKAN || choice == Backend.OPENCL || choice == Backend.GPU) {
                    File(engineCache, "startup.log").writeText("Initializing ${choice.label}\n")
                    if (choice == Backend.VULKAN && !vulkanLogInitialized) {
                        File(engineCache, "clvk.log").delete()
                        vulkanLogInitialized = true
                    }
                }
                NativeEngine(choice, File(path), engineCache, seed, applicationInfo.nativeLibraryDir)
            } catch (error: IllegalStateException) {
                if (backend != Backend.VULKAN.name || deviceLost) throw error
                val lost = runCatching {
                    File(engineCache, "clvk.log").useLines { lines ->
                        lines.any { "VK_ERROR_DEVICE_LOST" in it }
                    }
                }.getOrDefault(false)
                if (!lost) throw error
                deviceLost = true
                throw IllegalStateException(getString(R.string.vulkan_lost) + "\n" + error.message)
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

class VulkanEngineService : EngineService() {
    override val cacheName = "kata-vulkan"
}
