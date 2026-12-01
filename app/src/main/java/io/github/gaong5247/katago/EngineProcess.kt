package io.github.gaong5247.katago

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

internal class EngineProcessDied(cause: DeadObjectException) : IllegalStateException(
    "The engine process stopped", cause
)

internal class EngineProcess(private val context: Context) : Closeable {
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
            throw EngineProcessDied(error)
        }
        return RemoteEngine(endpoint, handle)
    }

    fun stats(): LongArray? = try {
        service.value?.stats()
    } catch (_: RemoteException) {
        null
    }

    private fun bind(): Boolean {
        bound = context.bindService(Intent(context, EngineService::class.java), connection, Context.BIND_AUTO_CREATE)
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
) : EngineSession {
    private val closed = AtomicBoolean()
    override val isAlive: Boolean get() = !closed.get() && service.asBinder().isBinderAlive

    override fun call(command: JSONObject): JSONObject = try {
        JSONObject(service.execute(handle, command.toString()))
    } catch (error: DeadObjectException) {
        throw EngineProcessDied(error)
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
