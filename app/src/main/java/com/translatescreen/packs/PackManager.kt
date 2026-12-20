package com.translatescreen.packs

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.translatescreen.BuildConfig
import com.translatescreen.model.MarianConfig
import com.translatescreen.model.MarianTokenizer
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
import java.security.DigestOutputStream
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
            val json = JSONObject(File(dir, "pack.json").readText())
            val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            when (json.optString("format")) {
                MarianPack.FORMAT -> MarianPack.parse(json).let {
                    PackStatus(it.id, it.source, it.target, it.version, bytes, MarianPack.FORMAT, it.displayName)
                }
                else -> InstalledPack.parse(json).let {
                    PackStatus(it.id, it.source, it.target, it.version, bytes)
                }
            }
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
            val (_, packJson) = stageArchive(archive, stage, entry.bytes, entry.assetName)
            requireIdentityMatches(packJson, entry)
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

    /**
     * Installs a pack archive chosen through the Storage Access Framework.
     *
     * Detects the archive layout (the legacy three-file pack or a MarianMT
     * model directory such as `zh-en/`), bounds and extracts every entry,
     * verifies sizes and SHA-256 digests, really loads the config/tokenizer
     * and all three ONNX graphs, synthesizes `pack.json`, and activates the
     * pack atomically. Returns the installed pack id.
     */
    suspend fun importArchive(uri: Uri, displayName: String?): String = installMutex.withLock {
        withContext(Dispatchers.IO) {
        val archive = File(root, ".import.zip.part")
        val stage = File(root, ".import.stage")
        var destination: File? = null
        var backup: File? = null
        try {
            val expected = queryDocumentSize(uri)
            mutableProgress.value = DownloadProgress("import", 0, expected, true)
            var total = 0L
            val opened = app.contentResolver.openInputStream(uri) ?: error("Could not open the selected document")
            opened.use { input ->
                FileOutputStream(archive).use { file ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer); if (n < 0) break
                        total += n
                        require(total <= 2L * 1024 * 1024 * 1024) { "Import archive exceeds the 2GB safety limit" }
                        file.write(buffer, 0, n)
                        if (expected > 0) mutableProgress.value = DownloadProgress("import", total, expected, true)
                    }
                    file.fd.sync()
                }
            }
            require(total > 1024) { "The selected file is not a pack archive" }
            if (expected > 0) require(total == expected) { "The import was truncated" }

            if (stage.exists()) stage.deleteRecursively()
            stage.mkdirs()

            val (id, _) = stageArchive(archive, stage, total, displayName)
            currentCoroutineContext().ensureActive()

            val dest = File(root, id)
            val bk = File(root, ".$id.backup")
            destination = dest
            backup = bk
            if (bk.exists()) bk.deleteRecursively()
            if (dest.exists()) check(dest.renameTo(bk)) { "Could not preserve previous pack" }
            try {
                check(stage.renameTo(dest)) { "Could not activate imported pack" }
                bk.deleteRecursively()
            } catch (failure: Throwable) {
                if (bk.exists() && !dest.exists()) bk.renameTo(dest)
                throw failure
            }
            id
        } finally {
            archive.delete()
            stage.deleteRecursively()
            val bk = backup
            val dest = destination
            if (bk != null && dest != null && bk.exists() && !dest.exists()) bk.renameTo(dest)
            mutableProgress.value = null
        }
        }
    }

    /**
     * Detects the archive layout (legacy three-file pack or a MarianMT model
     * directory), extracts it into [stage] with bounds and digests, fully
     * validates contents (config, tokenizer, all three ONNX graphs, device
     * ABI), persists `pack.json` for Marian packs, and returns the installed
     * id together with the pack metadata. Shared by SAF import and catalog
     * install so both accept the same real-world archives.
     */
    private suspend fun stageArchive(archive: File, stage: File, archiveBytes: Long, displayName: String?): Pair<String, JSONObject> {
        val layout = detectLayout(zipEntryNames(archive), displayName)
        return when (layout) {
            is ArchiveLayout.Legacy -> {
                extractBounded(archive, stage, archiveBytes)
                val json = JSONObject(File(stage, "pack.json").readText())
                val metadata = InstalledPack.parse(json)
                require(Build.VERSION.SDK_INT >= metadata.minAndroidApi && Build.SUPPORTED_ABIS.any { it in metadata.supportedAbis }) {
                    "Pack is not compatible with this Android device"
                }
                verifyPackFiles(stage, metadata)
                checkModelLoads(File(stage, "model.onnx"), metadata)
                metadata.id to json
            }
            is ArchiveLayout.Marian -> {
                val files = extractMarian(archive, stage, layout.prefix, archiveBytes)
                val json = validateMarian(stage, files, layout, displayName)
                val parsed = MarianPack.parse(json)
                require(Build.VERSION.SDK_INT >= parsed.minAndroidApi && Build.SUPPORTED_ABIS.any { it in parsed.supportedAbis }) {
                    "Pack is not compatible with this Android device"
                }
                // Persist the synthesized metadata: installed() and the
                // translator both read pack.json from the pack directory.
                File(stage, "pack.json").writeText(json.toString())
                parsed.id to json
            }
        }
    }

    /** A downloaded pack must be exactly the pack the catalog described. */
    private fun requireIdentityMatches(packJson: JSONObject, entry: PackEntry) {
        val identity = when (packJson.optString("format")) {
            MarianPack.FORMAT -> MarianPack.parse(packJson).let { Triple(it.id, it.source, it.target) to it.version }
            else -> InstalledPack.parse(packJson).let { Triple(it.id, it.source, it.target) to it.version }
        }
        require(identity.first == Triple(entry.id, entry.source, entry.target) && identity.second == entry.version) {
            "Pack metadata does not match the catalog"
        }
    }

    private fun queryDocumentSize(uri: Uri): Long {
        return runCatching {
            app.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) cursor.getLong(index) else -1L
            } ?: -1L
        }.getOrDefault(-1L).coerceAtLeast(0L)
    }

    private fun zipEntryNames(zip: File): List<String> {
        val names = ArrayList<String>(32)
        ZipInputStream(BufferedInputStream(zip.inputStream())).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val name = entry.name
                require(names.size < 64) { "Pack archive has too many entries" }
                require(name.length <= 200 && !name.startsWith("/") && !name.contains('\\') && !name.contains("..")) {
                    "Pack archive contains an unsafe entry name"
                }
                names.add(name)
                input.closeEntry()
            }
        }
        require(names.isNotEmpty()) { "Pack archive is empty" }
        return names
    }

    private sealed class ArchiveLayout {
        data object Legacy : ArchiveLayout()
        data class Marian(val prefix: String, val source: String, val target: String) : ArchiveLayout()
    }

    private fun detectLayout(names: List<String>, displayName: String?): ArchiveLayout {
        val files = names.filter { !it.endsWith("/") }
        val rootConfig = files.count { it == "config.json" }
        val dirConfigs = files.filter { it.endsWith("/config.json") }
        val hasLegacy = "pack.json" in files
        return when {
            hasLegacy && rootConfig == 0 && dirConfigs.isEmpty() -> ArchiveLayout.Legacy
            rootConfig == 1 && dirConfigs.isEmpty() -> {
                val (source, target) = pairFromFileName(displayName)
                ArchiveLayout.Marian("", source, target)
            }
            rootConfig == 0 && dirConfigs.size == 1 -> {
                val dir = dirConfigs[0].substringBeforeLast('/')
                require(!dir.contains('/')) { "Marian model directory must sit at the archive root" }
                val (source, target) = pairFromDirName(dir)
                ArchiveLayout.Marian("$dir/", source, target)
            }
            else -> error("Unrecognized pack archive layout (expected pack.json or a MarianMT model directory)")
        }
    }

    private fun pairFromDirName(dir: String): Pair<String, String> {
        val match = Regex("^(zh|en|es)-(zh|en|es)$").matchEntire(dir) ?: error("Cannot determine the language pair from '$dir'")
        val source = match.groupValues[1]; val target = match.groupValues[2]
        require(validPair(source, target)) { "Unsupported language pair" }
        return source to target
    }

    private fun pairFromFileName(displayName: String?): Pair<String, String> {
        val stem = displayName?.substringBeforeLast('.', displayName)
            ?.let { if (it.startsWith("mt-")) it.removePrefix("mt-") else it }
            ?: error("Cannot determine the language pair; name the archive mt-<source>-<target>.zip")
        return pairFromDirName(stem)
    }

    private suspend fun extractMarian(zip: File, destination: File, prefix: String, archiveSize: Long): List<MarianPackFile> {
        val seen = mutableSetOf<String>()
        val digests = HashMap<String, MessageDigest>(8)
        val sizes = HashMap<String, Long>(8)
        var expanded = 0L
        ZipInputStream(BufferedInputStream(zip.inputStream())).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (entry.isDirectory) { input.closeEntry(); continue }
                val raw = entry.name
                require(raw.startsWith(prefix)) { "Entry '$raw' is outside the model directory" }
                val name = raw.substring(prefix.length)
                require(name in MarianPack.REQUIRED_FILES) { "Unexpected model archive entry '$name'" }
                require(seen.add(name)) { "Duplicate model archive entry '$name'" }
                val digest = MessageDigest.getInstance("SHA-256")
                FileOutputStream(File(destination, name)).use { file ->
                    val hashed = DigestOutputStream(file, digest)
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer); if (n < 0) break
                        expanded += n
                        require(expanded <= 2L * 1024 * 1024 * 1024 && expanded <= archiveSize * 20) {
                            "Expanded model exceeds the safety limit"
                        }
                        hashed.write(buffer, 0, n)
                    }
                    hashed.flush()
                    file.fd.sync()
                }
                sizes[name] = File(destination, name).length()
                digests[name] = digest
                input.closeEntry()
            }
        }
        require(seen == MarianPack.REQUIRED_FILES.toSet()) {
            "Archive is missing required model files: ${(MarianPack.REQUIRED_FILES.toSet() - seen).joinToString()}"
        }
        return MarianPack.REQUIRED_FILES.map { name ->
            MarianPackFile(name, sizes.getValue(name), digests.getValue(name).digest().joinToString("") { "%02x".format(it) })
        }
    }

    /** Loads config, tokenizer, and all three ONNX graphs for real validation. */
    private fun validateMarian(stage: File, files: List<MarianPackFile>, layout: ArchiveLayout.Marian, displayName: String?): JSONObject {
        val config = MarianConfig.load(stage)
        val tokenizer = MarianTokenizer(
            File(stage, "source.spm").readBytes(),
            File(stage, "vocab.json").readBytes(),
        )
        require(tokenizer.eosTokenId == config.eosTokenId) { "vocab.json eos id disagrees with config.json" }
        require(tokenizer.unknownTokenId == 1) { "vocab.json does not map <unk> to id 1" }

        val options = OrtSession.SessionOptions()
        try {
            OrtEnvironment.getEnvironment().createSession(File(stage, "encoder_model_int8.onnx").absolutePath, options).use { session ->
                require("input_ids" in session.inputNames && "attention_mask" in session.inputNames) {
                    "Encoder graph does not expose input_ids/attention_mask"
                }
                require(session.outputNames.isNotEmpty()) { "Encoder graph has no outputs" }
            }
            OrtEnvironment.getEnvironment().createSession(File(stage, "decoder_model_int8.onnx").absolutePath, options).use { session ->
                for (name in listOf("encoder_attention_mask", "input_ids", "encoder_hidden_states")) {
                    require(name in session.inputNames) { "Decoder graph is missing input '$name'" }
                }
                require("logits" in session.outputNames) { "Decoder graph has no logits output" }
                require(session.outputNames.any { it.startsWith("present.") }) { "Decoder graph has no KV outputs" }
            }
            OrtEnvironment.getEnvironment().createSession(File(stage, "decoder_with_past_model_int8.onnx").absolutePath, options).use { session ->
                // The cached graph takes encoder information only through the
                // encoder KV cache; it has no encoder_hidden_states input.
                require("encoder_attention_mask" in session.inputNames && "input_ids" in session.inputNames) {
                    "decoder_with_past graph is missing encoder_attention_mask or input_ids"
                }
                require(session.inputNames.any { it.startsWith("past_key_values.") }) {
                    "decoder_with_past graph does not accept a KV cache"
                }
                require("logits" in session.outputNames) { "decoder_with_past graph has no logits output" }
                require(session.outputNames.any { it.startsWith("present.") }) { "decoder_with_past graph has no KV outputs" }
            }
        } finally {
            options.close()
        }

        val modelBytes = files.filter { it.name in MarianPack.ONNX_FILES }.sumOf { it.bytes }
        val version = MarianPack.deriveVersion(files)
        val pairName = "${layout.source}→${layout.target}"
        return MarianPack.synthesize(
            id = "mt-${layout.source}-${layout.target}",
            source = layout.source,
            target = layout.target,
            version = version,
            displayName = displayName?.takeIf { it.isNotBlank() }?.take(120) ?: "MarianMT $pairName · int8 ONNX",
            files = files,
            modelBytes = modelBytes,
            maxWorkingSetBytes = modelBytes + 192L * 1024 * 1024,
            numBeams = config.numBeams,
            maxNewTokens = minOf(160, config.maxLength - 1),
            lengthPenalty = MarianPack.LENGTH_PENALTY_DEFAULT,
            noRepeatNgramSize = MarianPack.NO_REPEAT_NGRAM_DEFAULT,
        )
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
