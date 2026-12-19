package com.translatescreen.packs

import android.content.Context
import android.os.Build
import com.translatescreen.BuildConfig
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

class PackManager(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.filesDir, "language-packs").apply { check(mkdirs() || isDirectory) { "Could not create private language-pack storage" } }
    private val mutableProgress = MutableStateFlow<DownloadProgress?>(null)
    private val installMutex = Mutex()
    val progress: StateFlow<DownloadProgress?> = mutableProgress

    init { recoverInterruptedInstalls() }

    private fun recoverInterruptedInstalls() {
        val children = root.listFiles() ?: return
        for (child in children) {
            val match = Regex("^\\.([a-z0-9][a-z0-9-]{1,63})\\.(backup|stage|zip\\.part)$").matchEntire(child.name) ?: continue
            val id = match.groupValues[1]
            when (match.groupValues[2]) {
                "backup" -> {
                    val active = File(root, id)
                    if (!active.exists()) child.renameTo(active) else child.deleteRecursively()
                }
                else -> child.deleteRecursively()
            }
        }
    }

    suspend fun discover(): List<PackEntry> = withContext(Dispatchers.IO) {
        val releases = JSONArray(requestText(BuildConfig.PACK_RELEASES_API))
        val result = mutableListOf<PackEntry>()
        for (i in 0 until releases.length()) {
            val release = releases.getJSONObject(i)
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
            val assets = release.optJSONArray("assets") ?: continue
            val catalog = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name") == "packs-index.json" } ?: continue
            val assetList = (0 until assets.length()).map { assets.getJSONObject(it) }
            val assetByName = assetList.associateBy { it.getString("name") }
            require(assetByName.size == assetList.size) { "Release has duplicate asset names" }
            val index = JSONObject(requestText(catalog.getString("browser_download_url")))
            val packs = index.optJSONArray("packs") ?: continue
            for (j in 0 until packs.length()) {
                val item = packs.getJSONObject(j)
                val asset = assetByName[item.optString("assetName")] ?: continue
                result += PackEntry.parse(JSONObject().apply {
                    put("id", item.getString("id")); put("source", item.getString("source")); put("target", item.getString("target"));
                    put("version", item.getString("version")); put("assetName", item.getString("assetName")); put("sha256", item.getString("sha256"));
                    put("bytes", item.optLong("bytes", asset.optLong("size"))); put("url", asset.getString("browser_download_url"))
                })
            }
        }
        require(result.map { it.id }.distinct().size == result.size) { "Catalog contains duplicate pack identifiers" }
        result.sortedWith(compareBy(PackEntry::source, PackEntry::target))
    }

    private fun validateEntry(candidate: PackEntry): PackEntry = PackEntry.parse(JSONObject().apply {
        put("id", candidate.id); put("source", candidate.source); put("target", candidate.target)
        put("version", candidate.version); put("assetName", candidate.assetName); put("sha256", candidate.sha256)
        put("bytes", candidate.bytes); put("url", candidate.url)
    })

    fun installed(): List<PackStatus> = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.mapNotNull { dir ->
        runCatching {
            val metadata = InstalledPack.parse(JSONObject(File(dir, "pack.json").readText()))
            PackStatus(metadata.id, metadata.source, metadata.target, metadata.version, dir.walkTopDown().filter { it.isFile }.sumOf { it.length() })
        }.getOrNull()
    } ?: emptyList()

    suspend fun install(candidate: PackEntry) = installMutex.withLock {
        val entry = validateEntry(candidate)
        withContext(Dispatchers.IO) {
        mutableProgress.value = DownloadProgress(entry.id, 0, entry.bytes, true)
        val archive = File(root, ".${entry.id}.zip.part")
        val stage = File(root, ".${entry.id}.stage")
        val destination = File(root, entry.id)
        val backup = File(root, ".${entry.id}.backup")
        try {
            download(entry, archive)
            currentCoroutineContext().ensureActive()
            check(sha256(archive) == entry.sha256) { "Pack archive SHA-256 verification failed" }
            if (stage.exists()) stage.deleteRecursively()
            stage.mkdirs()
            extractBounded(archive, stage, entry.bytes)
            val metadata = InstalledPack.parse(JSONObject(File(stage, "pack.json").readText()))
            require(metadata.id == entry.id && metadata.source == entry.source && metadata.target == entry.target && metadata.version == entry.version) { "Pack metadata does not match the catalog" }
            require(Build.VERSION.SDK_INT >= metadata.minAndroidApi && Build.SUPPORTED_ABIS.any { it in metadata.supportedAbis }) { "Pack is not compatible with this Android device" }
            verifyPackFiles(stage, metadata)
            checkModelLoads(File(stage, "model.onnx"), metadata)
            currentCoroutineContext().ensureActive()
            if (backup.exists()) backup.deleteRecursively()
            if (destination.exists()) check(destination.renameTo(backup)) { "Could not preserve previous pack" }
            try {
                check(stage.renameTo(destination)) { "Could not activate new pack" }
                backup.deleteRecursively()
            } catch (failure: Throwable) {
                if (backup.exists()) backup.renameTo(destination)
                throw failure
            }
        } finally {
            archive.delete()
            stage.deleteRecursively()
            if (backup.exists() && !destination.exists()) backup.renameTo(destination)
            mutableProgress.value = null
        }
        }
    }

    suspend fun remove(id: String) = installMutex.withLock {
        withContext(Dispatchers.IO) {
        require(id.matches(Regex("[a-z0-9][a-z0-9-]{1,63}"))) { "Invalid pack identifier" }
        val dir = File(root, id)
        require(dir.canonicalFile.parentFile == root.canonicalFile) { "Invalid pack path" }
        check(!mutableProgress.value.let { it?.id == id && it.active }) { "Cannot remove a downloading pack" }
        check(!dir.exists() || dir.deleteRecursively()) { "Could not remove language pack" }
        }
    }

    fun packDirectory(id: String): File? {
        val dir = File(root, id)
        if (!dir.isDirectory || dir.canonicalFile.parentFile != root.canonicalFile) return null
        return dir
    }

    private suspend fun download(entry: PackEntry, output: File) {
        var connection: HttpURLConnection? = null
        try {
            connection = openHttps(entry.url)
            connection.connectTimeout = 15_000; connection.readTimeout = 30_000
            check(connection.responseCode in 200..299) { "Pack download failed (HTTP ${connection.responseCode})" }
            require(connection.url.protocol == "https" && connection.url.host.lowercase(Locale.ROOT) in setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")) { "Unapproved redirect host" }
            val expected = connection.contentLengthLong
            if (expected > 0) require(expected <= 2L * 1024 * 1024 * 1024 && expected == entry.bytes) { "Pack size differs from catalog" }
            var total = 0L
            var lastProgressAt = 0L
            connection.inputStream.use { input -> FileOutputStream(output).use { file ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer); if (read < 0) break
                    total += read
                    require(total <= entry.bytes) { "Pack exceeds declared size" }
                    file.write(buffer, 0, read)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastProgressAt >= 500 || total == entry.bytes) {
                        mutableProgress.value = DownloadProgress(entry.id, total, entry.bytes, true)
                        lastProgressAt = now
                    }
                }
                file.fd.sync()
            } }
            require(total == entry.bytes) { "Pack download was truncated" }
        } finally { connection?.disconnect() }
    }

    private suspend fun extractBounded(zip: File, destination: File, archiveSize: Long) {
        val seen = mutableSetOf<String>(); var expanded = 0L
        ZipInputStream(BufferedInputStream(zip.inputStream())).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val name = entry.name
                require(name in setOf("pack.json", "model.onnx", "vocab.txt") && !entry.isDirectory) { "Unexpected or unsafe pack archive entry" }
                require(seen.add(name)) { "Duplicate pack archive entry" }
                val output = File(destination, name)
                FileOutputStream(output).use { file ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer); if (n < 0) break
                        expanded += n
                        require(expanded <= 2L * 1024 * 1024 * 1024 && expanded <= archiveSize * 20) { "Expanded pack exceeds safety limit" }
                        file.write(buffer, 0, n)
                    }
                    file.fd.sync()
                }
                input.closeEntry()
            }
        }
        require(seen == setOf("pack.json", "model.onnx", "vocab.txt")) { "Pack archive is missing required files" }
    }

    private suspend fun verifyPackFiles(dir: File, pack: InstalledPack) {
        val model = File(dir, "model.onnx"); val vocab = File(dir, "vocab.txt")
        require(model.isFile && model.length() == pack.modelBytes && sha256(model) == pack.modelSha256) { "Model integrity check failed" }
        require(vocab.isFile && vocab.length() == pack.vocabBytes && sha256(vocab) == pack.vocabSha256) { "Vocabulary integrity check failed" }
        require(vocab.readLines().size > maxOf(pack.bosTokenId, pack.eosTokenId, pack.unknownTokenId)) { "Vocabulary token IDs are out of range" }
    }

    private fun checkModelLoads(model: File, pack: InstalledPack) {
        val options = OrtSession.SessionOptions()
        try {
            OrtEnvironment.getEnvironment().createSession(model.absolutePath, options).use { session ->
                require(session.inputNames == setOf(pack.inputIdsName, pack.attentionMaskName)) { "ONNX graph inputs do not match the pack contract" }
                require(pack.outputLogitsName in session.outputNames) { "ONNX graph logits output is missing" }
            }
        } finally { options.close() }
    }

    private fun requestText(address: String): String {
        val connection = openHttps(address)
        return try {
            connection.connectTimeout = 15_000; connection.readTimeout = 30_000
            check(connection.responseCode in 200..299) { "Pack catalog request failed (HTTP ${connection.responseCode})" }
            require(connection.url.host.lowercase(Locale.ROOT) in setOf("api.github.com", "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")) { "Unapproved redirect host" }
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer); if (read < 0) break
                    require(output.size() + read <= 8 * 1024 * 1024) { "Catalog is too large" }
                    output.write(buffer, 0, read)
                }
                output.toString(Charsets.UTF_8.name())
            }
        } finally { connection.disconnect() }
    }

    private fun openHttps(address: String): HttpURLConnection {
        var url = URL(address)
        repeat(6) { hop ->
            require(url.protocol == "https" && url.port in setOf(-1, 443) && url.host.lowercase(Locale.ROOT) in setOf("api.github.com", "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")) { "Unapproved download host" }
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000; readTimeout = 30_000
                setRequestProperty("User-Agent", "TranslateYourScreen/0.1")
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                require(!location.isNullOrBlank() && hop < 5) { "Too many or malformed pack-server redirects" }
                url = URL(url, location)
            } else return connection
        }
        error("Too many pack-server redirects")
    }

    private suspend fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer); if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

data class DownloadProgress(val id: String, val received: Long, val total: Long, val active: Boolean)
