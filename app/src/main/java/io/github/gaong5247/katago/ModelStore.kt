package io.github.gaong5247.katago

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

data class Model(
    val id: String,
    val name: String,
    val profile: String,
    val architecture: String,
    val filename: String,
    val bytes: Long,
    val sha256: String,
    val elo: String,
    val bundled: Boolean,
    val url: String?,
    val installed: Boolean,
) {
    val onnx get() = filename.endsWith(".onnx") || filename.endsWith(".onnx.gz")

    val supported: Boolean
        get() = (onnx && BuildConfig.HAS_ONNX) || filename.endsWith(".bin.gz") || filename.endsWith(".bin") ||
            filename.endsWith(".txt.gz") || filename.endsWith(".txt")
}

internal class ModelStore(private val context: Context) {
    private val root = File(context.filesDir, "models").apply { mkdirs() }
    private val preferences = context.getSharedPreferences("model-settings", Context.MODE_PRIVATE)
    private val catalog by lazy {
        context.assets.open("models/catalog.json").bufferedReader().use { JSONObject(it.readText()) }
    }
    val bundledDefault: String get() = catalog.getString("default")
    val selectedId: String get() = preferences.getString("selected", bundledDefault) ?: bundledDefault
    fun backendFor(modelId: String): Backend = runCatching {
        Backend.valueOf(preferences.getString("backend-$modelId", "AUTO") ?: "AUTO")
    }.getOrDefault(Backend.AUTO)

    fun setDefault(model: Model, backend: Backend) {
        preferences.edit().putString("selected", model.id)
            .putString("backend-${model.id}", backend.name).apply()
    }

    fun knownModels(): List<Model> {
        val models = catalog.getJSONArray("models")
        val official = (0 until models.length()).map { index ->
            val info = models.getJSONObject(index)
            val filename = info.getString("url").substringAfterLast('/')
            val bundled = info.getBoolean("bundled")
            Model(
                info.getString("profile"), info.getString("name"), info.getString("profile"),
                info.getString("architecture"), filename, info.getLong("bytes"),
                info.getString("sha256"), info.getString("elo"), bundled, info.getString("url"),
                bundled || File(root, filename).isFile,
            )
        }
        val imported = root.listFiles().orEmpty().filter { it.name.endsWith(".json") }.mapNotNull { file ->
            runCatching {
                val info = JSONObject(file.readText())
                val filename = info.getString("filename")
                val modelFile = File(root, filename)
                if (!modelFile.isFile) return@runCatching null
                Model(
                    file.nameWithoutExtension, info.getString("name"), "imported", "",
                    filename, modelFile.length(), info.getString("sha256"), "",
                    false, null, true,
                )
            }.getOrNull()
        }
        return official + imported.sortedBy { it.name }
    }

    // Check immediately before opening the engine, after the prior session
    // has released its weights. Extracting and hashing only use a small buffer.
    fun checkMemory(file: File) {
        val bytes = file.length()
        if (bytes < 90L * 1024 * 1024) return
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val needed = bytes * 5 + 256L * 1024 * 1024
        check(!memory.lowMemory && memory.availMem >= needed) {
            context.getString(R.string.model_memory, memory.availMem / 1048576, needed / 1048576)
        }
    }

    fun materialize(model: Model): File {
        check(model.supported) { "This build accepts KataGo .bin and .txt weights. ONNX requires an ONNX backend." }
        val destination = File(root, model.filename)
        if (destination.isFile && digest(destination) == model.sha256) return destination
        check(model.bundled) { "Model is missing or failed its SHA-256 integrity check." }
        context.assets.open("models/${model.filename}.asset").use { input ->
            install(input, destination, model.bytes, model.sha256)
        }
        return destination
    }

    fun import(uri: Uri): Model {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
            null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: throw IllegalArgumentException("No model filename was provided")
        val suffix = listOf(".bin.gz", ".onnx.gz", ".txt.gz", ".bin", ".onnx", ".txt")
            .firstOrNull { name.endsWith(it, ignoreCase = true) }
            ?: throw IllegalArgumentException("Unsupported model file extension")
        val id = UUID.randomUUID().toString()
        val filename = id + suffix
        val destination = File(root, filename)
        val metadata = File(root, "$id.json")
        try {
            val input = context.contentResolver.openInputStream(uri) ?: error("Could not open model")
            val sha = input.use { install(it, destination, MAX_BYTES, null) }
            metadata.writeText(JSONObject().put("name", name).put("filename", filename)
                .put("sha256", sha).toString())
            return knownModels().first { it.id == id }
        } catch (error: Exception) {
            destination.delete()
            metadata.delete()
            throw error
        }
    }

    fun download(model: Model) {
        val url = URI.create(requireNotNull(model.url)).toURL()
        val connection = url.openConnection().apply {
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        connection.getInputStream().use { install(it, File(root, model.filename), model.bytes, model.sha256) }
    }

    fun officialStrongest(): String {
        val connection = URI.create("https://katagotraining.org/networks/").toURL().openConnection().apply {
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        val page = connection.getInputStream().bufferedReader().use { it.readText() }
        return requireNotNull(
            Regex("Strongest confidently-rated network:</span>\\s*<a[^>]+>([^<]+)").find(page),
        ) { "Official network listing did not contain a strongest model." }.groupValues[1]
    }

    fun delete(model: Model) {
        require(!model.bundled && model.id != selectedId) { "Select another model before deleting this one" }
        Files.deleteIfExists(File(root, model.filename).toPath())
        Files.deleteIfExists(File(root, "${model.id}.json").toPath())
    }

    private fun install(input: InputStream, file: File, maxBytes: Long, expected: String?): String {
        val temporary = File.createTempFile("model-", ".part", root)
        val hash = MessageDigest.getInstance("SHA-256")
        try {
            var count = 0L
            temporary.outputStream().buffered().use { output ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    count += read
                    require(count <= maxBytes) { "Model exceeds its expected size" }
                    hash.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
            val actual = hash.digest().toHex()
            require(count > 0 && (expected == null || (count == maxBytes && actual == expected))) {
                "Model size or SHA-256 does not match"
            }
            Files.move(temporary.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return actual
        } finally {
            temporary.delete()
        }
    }

    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                hash.update(buffer, 0, read)
            }
        }
        return hash.digest().toHex()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    companion object { private const val MAX_BYTES = 1024L * 1024 * 1024 }
}
