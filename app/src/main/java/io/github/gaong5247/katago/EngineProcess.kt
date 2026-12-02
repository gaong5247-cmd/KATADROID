package io.github.gaong5247.katago

import android.app.ActivityManager
import android.os.Build
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal interface EngineSession : Closeable {
    val isAlive: Boolean
    fun call(command: JSONObject): JSONObject
    fun cancel(generation: Long)
}

internal class EngineProcessDied(detail: String, cause: DeadObjectException) :
    IllegalStateException(detail, cause)

internal class EngineProcess(
    private val context: Context,
    private val vulkan: Boolean = false,
) : Closeable {
    private val processSuffix = if (vulkan) ":vulkan" else ":engine"
    private val cacheName = if (vulkan) "kata-vulkan" else "kata"

    private fun stopped(backend: Backend, cause: DeadObjectException): EngineProcessDied {
        fun lastLines(filename: String): String = runCatching {
            File(context.cacheDir, "$cacheName/$filename").bufferedReader().use { reader ->
                val tail = ArrayDeque<String>()
                reader.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                    if (tail.size == 5) tail.removeFirst()
                    tail.addLast(line.take(600))
                }
                tail.joinToString("\n")
            }
        }.getOrDefault("")
        val recent = lastLines("startup.log")
        val driverLog = if (vulkan) lastLines("clvk.log") else ""
        val exit = if (Build.VERSION.SDK_INT >= 30) runCatching {
            val manager = context.getSystemService(ActivityManager::class.java)
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .firstOrNull { it.processName == context.packageName + processSuffix &&
                    System.currentTimeMillis() - it.timestamp < 30_000 }
                ?.let { "Android exit reason=${it.reason}, status=${it.status}: ${it.description.orEmpty()}" }
                .orEmpty()
        }.getOrDefault("") else ""
        return EngineProcessDied(
            listOf("${backend.label}: engine process stopped", exit, recent, driverLog)
                .filter { it.isNotBlank() }.joinToString("\n"), cause)
    }

    private val service = MutableStateFlow<IEngineService?>(null)
    private var bound = false
    private var closed = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.value = IEngineService.Stub.asInterface(binder)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service.value = null
        }

        override fun onBindingDied(name: ComponentName) {
            unbind()
            if (!closed) bind()
        }

        override fun onNullBinding(name: ComponentName) = unbind()
    }

    suspend fun open(backend: Backend, file: File, seed: Long): EngineSession {
        val endpoint = withContext(Dispatchers.Main.immediate) {
            check(!closed) { "Engine client closed" }
            if (!bound) check(bind()) { "Unable to start the engine process" }
            withTimeoutOrNull(15_000) { service.filterNotNull().first { it.asBinder().isBinderAlive } }
                ?: error("The engine process did not connect")
        }
        val handle = try {
            endpoint.open(backend.name, file.absolutePath, seed)
        } catch (error: DeadObjectException) {
            throw stopped(backend, error)
        }
        return RemoteEngine(endpoint, handle) { stopped(backend, it) }
    }

    fun stats(): LongArray? = try {
        service.value?.stats()
    } catch (_: RemoteException) {
        null
    }

    private fun bind(): Boolean {
        val target = if (vulkan) VulkanEngineService::class.java else EngineService::class.java
        bound = context.bindService(Intent(context, target), connection, Context.BIND_AUTO_CREATE)
        return bound
    }

    private fun unbind() {
        service.value = null
        if (bound) {
            context.unbindService(connection)
            bound = false
        }
    }

    // The view model owns the binding on the main thread.
    override fun close() {
        closed = true
        unbind()
    }
}

private class RemoteEngine(
    private val service: IEngineService,
    private val handle: Long,
    private val onDeath: (DeadObjectException) -> EngineProcessDied,
) : EngineSession {
    private val closed = AtomicBoolean()
    override val isAlive: Boolean get() = !closed.get() && service.asBinder().isBinderAlive

    override fun call(command: JSONObject): JSONObject = try {
        JSONObject(service.execute(handle, command.toString()))
    } catch (error: DeadObjectException) {
        throw onDeath(error)
    }

    override fun cancel(generation: Long) {
        if (!isAlive) return
        try {
            service.cancel(handle, generation)
        } catch (_: RemoteException) {
            // A terminated worker has already stopped its search.
        }
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) service.releaseAsync(handle)
            else service.release(handle)
        } catch (_: RemoteException) {
            // Process death also releases all its engine sessions.
        }
    }
}
