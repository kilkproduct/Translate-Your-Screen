package com.translatescreen.pipeline

import com.translatescreen.packs.InstalledPack
import com.translatescreen.packs.MarianPack
import com.translatescreen.packs.PackManager
import org.json.JSONObject
import java.io.Closeable
import java.io.File

class MissingLanguagePackException(source: String, target: String) :
    IllegalStateException("Install the $source → $target language pack before translating offline.")

/**
 * Offline translation facade over the Rust engine in `tys_core`.
 *
 * Both pack formats run through `NativeEngine` (JNI): the MarianMT pack
 * beam-searches with the exported int8 graphs, the legacy wordpiece pack
 * decodes greedily — both on ONNX Runtime CPU, loaded dynamically from the
 * libonnxruntime.so the onnxruntime-android AAR ships. NNAPI is not used:
 * the Marian KV-cache shapes recompile per step and MatMulInteger coverage
 * is driver-dependent, so CPU is the supported backend for both formats.
 *
 * Kotlin keeps pack discovery, fingerprint caching, and telemetry; tensor
 * work lives in Rust.
 */
class OfflineTranslator(
    private val packs: PackManager,
    context: android.content.Context,
    private val telemetry: PipelineTelemetry,
) : Closeable {
    private val appContext = context.applicationContext

    private data class LoadedHandle(
        val handle: Long,
        val fingerprint: String,
        val backend: String,
        val marian: Boolean,
    )

    private val handles = mutableMapOf<String, LoadedHandle>()
    @Volatile
    private var backendIssue: String? = null

    val activeBackend: String
        get() = handles.values.lastOrNull()?.backend ?: "Not initialized"

    val initializationIssue: String?
        get() = backendIssue

    @Synchronized
    fun translate(source: String, target: String, text: String, ensureActive: () -> Unit = {}): String {
        require(text.isNotBlank()) { "Text must not be empty" }
        val match = packs.installed().firstOrNull { it.source == source && it.target == target }
            ?: throw MissingLanguagePackException(source, target)
        val directory = packs.packDirectory(match.id) ?: throw MissingLanguagePackException(source, target)
        val metadataFile = File(directory, "pack.json")
        val format = runCatching { JSONObject(metadataFile.readText()).optString("format") }.getOrDefault("")
        return if (format == MarianPack.FORMAT) {
            translateMarian(match.id, directory, metadataFile, text, ensureActive)
        } else {
            translateLegacy(match.id, metadataFile, text, ensureActive)
        }
    }

    private fun translateMarian(
        id: String,
        directory: File,
        metadataFile: File,
        text: String,
        ensureActive: () -> Unit,
    ): String {
        val metadata = MarianPack.parse(JSONObject(metadataFile.readText()))
        val fingerprint = fingerprintOf(metadata)
        val cached = handles[id]
        val loaded = if (cached?.fingerprint == fingerprint && cached.marian) {
            cached
        } else {
            tracked(DiagnosticStep.MODEL_LOAD) {
                closeAll()
                loadMarian(id, directory, metadata).also { handles[id] = it }
            }
        }
        ensureActive()
        val result = tracked(DiagnosticStep.INFERENCE) { JSONObject(NativeEngine.engineTranslate(loaded.handle, text)) }
        telemetry.stage("mtEncode", result.optLong("encodeMs", 0))
        telemetry.stage("mtBeam", result.optLong("beamMs", 0))
        val steps = result.optLong("steps", 0)
        telemetry.update {
            copy(
                lastDecodeSteps = steps,
                lastSourceTokens = result.optLong("sourceTokens", 0),
                lastOutputTokens = result.optLong("outputTokens", 0),
            )
        }
        return result.getString("text")
    }

    private fun translateLegacy(
        id: String,
        metadataFile: File,
        text: String,
        ensureActive: () -> Unit,
    ): String {
        val metadata = InstalledPack.parse(JSONObject(metadataFile.readText()))
        val fingerprint =
            "${metadata.modelSha256}:${metadata.vocabSha256}:${metadata.version}"
        val cached = handles[id]
        val loaded = if (cached?.fingerprint == fingerprint && !cached.marian) {
            cached
        } else {
            tracked(DiagnosticStep.MODEL_LOAD) {
                closeAll()
                loadLegacy(id, metadata).also { handles[id] = it }
            }
        }
        ensureActive()
        val result = tracked(DiagnosticStep.INFERENCE) { JSONObject(NativeEngine.engineTranslate(loaded.handle, text)) }
        return result.getString("text")
    }

    private inline fun <T> tracked(step: DiagnosticStep, block: () -> T): T {
        telemetry.beginStep(step)
        return try { block().also { telemetry.endStep(step) } }
        catch (error: Throwable) { telemetry.endStep(step, false, error); throw error }
    }

    private fun fingerprintOf(metadata: MarianPack): String =
        metadata.files.joinToString(":") { "${it.name}:${it.sha256}" } + ":${metadata.version}"

    private fun loadMarian(id: String, directory: File, metadata: MarianPack): LoadedHandle {
        val started = System.nanoTime()
        require(android.os.Build.VERSION.SDK_INT >= metadata.minAndroidApi &&
            android.os.Build.SUPPORTED_ABIS.any { it in metadata.supportedAbis }) {
            "Installed pack is incompatible with this device"
        }
        val handle = NativeEngine.engineCreate(
            directory.absolutePath,
            NativeEngine.dylibPath(appContext),
            2,
        )
        if (handle == 0L) error("Rust engine refused to load pack $id")
        telemetry.stage("modelInitialization", (System.nanoTime() - started).coerceAtLeast(0) / 1_000_000)
        val backend = "ONNX Runtime CPU, MarianMT int8, ${metadata.numBeams}-beam. " +
            "NNAPI skipped: dynamic KV-cache shapes recompile per step and " +
            "MatMulInteger coverage is driver-dependent"
        backendIssue = null
        return LoadedHandle(handle, fingerprintOf(metadata), backend, marian = true)
    }

    private fun loadLegacy(id: String, metadata: InstalledPack): LoadedHandle {
        val started = System.nanoTime()
        val directory = packs.packDirectory(id) ?: throw MissingLanguagePackException("?", "?")
        require(android.os.Build.VERSION.SDK_INT >= metadata.minAndroidApi &&
            android.os.Build.SUPPORTED_ABIS.any { it in metadata.supportedAbis }) {
            "Installed pack is incompatible with this device"
        }
        val handle = NativeEngine.engineCreate(
            directory.absolutePath,
            NativeEngine.dylibPath(appContext),
            2,
        )
        if (handle == 0L) error("Rust engine refused to load pack $id")
        telemetry.stage("modelInitialization", (System.nanoTime() - started).coerceAtLeast(0) / 1_000_000)
        val backend = "ONNX Runtime CPU"
        backendIssue = null
        return LoadedHandle(
            handle,
            "${metadata.modelSha256}:${metadata.vocabSha256}:${metadata.version}",
            backend,
            marian = false,
        )
    }

    private fun closeAll() {
        handles.values.forEach { NativeEngine.engineClose(it.handle) }
        handles.clear()
    }

    @Synchronized
    override fun close() {
        closeAll()
    }
}
