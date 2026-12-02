package io.github.gaong5247.katago

import java.io.Closeable
import java.io.File
import org.json.JSONObject

enum class Backend(val label: String) {
    AUTO("Auto"), CPU("CPU Eigen"), GPU("GPU (OpenCL / Vulkan)"),
    VULKAN("Vulkan GPU (clvk)"), OPENCL("System OpenCL GPU"),
    ONNX_CPU("ONNX Runtime CPU"), NPU("Qualcomm QNN HTP");

    fun available() = when (this) {
        GPU, VULKAN, OPENCL -> BuildConfig.HAS_GPU
        ONNX_CPU -> BuildConfig.HAS_ONNX
        NPU -> BuildConfig.HAS_QNN_RUNTIME
        else -> true
    }
}

internal interface NativeApi {
    fun open(model: ByteArray, cache: ByteArray, threads: Int, seed: ByteArray, provider: ByteArray, runtime: ByteArray): Long
    fun call(handle: Long, input: ByteArray): ByteArray
    fun cancel(handle: Long, generation: Long)
    fun close(handle: Long)
}

internal object NativeCpu : NativeApi {
    init { System.loadLibrary("katago_cpu") }
    external override fun open(model: ByteArray, cache: ByteArray, threads: Int, seed: ByteArray, provider: ByteArray, runtime: ByteArray): Long
    external override fun call(handle: Long, input: ByteArray): ByteArray
    external override fun cancel(handle: Long, generation: Long)
    external override fun close(handle: Long)
}

internal object NativeGpu : NativeApi {
    init { System.loadLibrary("katago_gpu") }
    external override fun open(model: ByteArray, cache: ByteArray, threads: Int, seed: ByteArray, provider: ByteArray, runtime: ByteArray): Long
    external override fun call(handle: Long, input: ByteArray): ByteArray
    external override fun cancel(handle: Long, generation: Long)
    external override fun close(handle: Long)
}

internal object NativeVulkan : NativeApi {
    init { System.loadLibrary("katago_vulkan") }
    external override fun open(model: ByteArray, cache: ByteArray, threads: Int, seed: ByteArray, provider: ByteArray, runtime: ByteArray): Long
    external override fun call(handle: Long, input: ByteArray): ByteArray
    external override fun cancel(handle: Long, generation: Long)
    external override fun close(handle: Long)
}

internal object NativeOnnx : NativeApi {
    init { System.loadLibrary("katago_onnx") }
    external override fun open(model: ByteArray, cache: ByteArray, threads: Int, seed: ByteArray, provider: ByteArray, runtime: ByteArray): Long
    external override fun call(handle: Long, input: ByteArray): ByteArray
    external override fun cancel(handle: Long, generation: Long)
    external override fun close(handle: Long)
}

internal class NativeEngine(
    backend: Backend,
    model: File?,
    cache: File,
    seed: Long = 0L,
    runtimeDirectory: String = "",
) : Closeable {
    private val api = when (backend) {
        Backend.GPU, Backend.OPENCL -> NativeGpu
        Backend.VULKAN -> NativeVulkan
        Backend.ONNX_CPU, Backend.NPU -> NativeOnnx
        else -> NativeCpu
    }
    private val handle = api.open(
        (model?.absolutePath ?: "").encodeToByteArray(),
        cache.absolutePath.encodeToByteArray(),
        4,
        seed.toString().encodeToByteArray(),
        (if (backend == Backend.NPU) "qnn" else "").encodeToByteArray(),
        runtimeDirectory.encodeToByteArray(),
    )

    fun call(command: JSONObject): JSONObject =
        JSONObject(api.call(handle, command.toString().encodeToByteArray()).decodeToString())

    fun cancel(generation: Long) = api.cancel(handle, generation)
    override fun close() = api.close(handle)
}

internal fun command(action: String, vararg fields: Pair<String, Any?>) =
    JSONObject().put("action", action).apply { fields.forEach { (key, value) -> put(key, value) } }
