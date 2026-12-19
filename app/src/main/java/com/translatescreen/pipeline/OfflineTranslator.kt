package com.translatescreen.pipeline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.translatescreen.model.MarianConfig
import com.translatescreen.model.MarianTranslator
import com.translatescreen.packs.InstalledPack
import com.translatescreen.packs.MarianPack
import com.translatescreen.packs.PackManager
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Locale

class MissingLanguagePackException(source: String, target: String) : IllegalStateException("Install the $source → $target language pack before translating offline.")

/**
 * ONNX causal decoder contract: input_ids and attention_mask are int64 [1, sequence];
 * output logits are float [1, sequence, vocabulary] or [1, vocabulary]. It decodes
 * greedily with the pack's WordPiece vocabulary and language-direction token.
 * NNAPI is attempted when Android reports its Neural Networks API; unsupported graphs/devices
 * fail over to ONNX Runtime CPU. Provider attachment is not a claim that every node is accelerated.
 */
class OfflineTranslator(private val packs: PackManager, context: android.content.Context, private val telemetry: PipelineTelemetry) : Closeable {
    private val appContext = context.applicationContext
    private val environment = OrtEnvironment.getEnvironment()
    private val sessions = mutableMapOf<String, LoadedModel>()
    private val marianModels = mutableMapOf<String, LoadedMarian>()
    @Volatile private var backendIssue: String? = null
    val activeBackend: String get() =
        sessions.values.lastOrNull()?.backend
            ?: marianModels.values.lastOrNull()?.backend
            ?: "Not initialized"
    val initializationIssue: String? get() = backendIssue

    @Synchronized
    fun translate(source: String, target: String, text: String, ensureActive: () -> Unit = {}): String {
        require(text.isNotBlank()) { "Text must not be empty" }
        val match = packs.installed().firstOrNull { it.source == source && it.target == target } ?: throw MissingLanguagePackException(source, target)
        val directory = packs.packDirectory(match.id) ?: throw MissingLanguagePackException(source, target)
        val metadataFile = File(directory, "pack.json")
        val format = runCatching { JSONObject(metadataFile.readText()).optString("format") }.getOrDefault("")
        return if (format == MarianPack.FORMAT) {
            translateMarian(match.id, directory, metadataFile, text, ensureActive)
        } else {
            translateLegacy(match.id, metadataFile, text, ensureActive)
        }
    }

    private fun translateLegacy(id: String, metadataFile: File, text: String, ensureActive: () -> Unit): String {
        val fingerprint = InstalledPack.parse(JSONObject(metadataFile.readText())).let { "${it.modelSha256}:${it.vocabSha256}:${it.version}" }
        val cached = sessions[id]
        val loaded = if (cached?.fingerprint == fingerprint) cached else {
            sessions.values.forEach { it.close() }
            sessions.clear()
            marianModels.values.forEach { it.close() }
            marianModels.clear()
            load(id).also { sessions[id] = it }
        }
        return loaded.translate(text, ensureActive)
    }

    private fun translateMarian(id: String, directory: File, metadataFile: File, text: String, ensureActive: () -> Unit): String {
        val metadata = MarianPack.parse(JSONObject(metadataFile.readText()))
        val fingerprint = metadata.files.joinToString(":") { "${it.name}:${it.sha256}" } + ":${metadata.version}"
        val cached = marianModels[id]
        val loaded = if (cached?.fingerprint == fingerprint) cached else {
            marianModels.values.forEach { it.close() }
            marianModels.clear()
            sessions.values.forEach { it.close() }
            sessions.clear()
            loadMarian(id, directory, metadata).also { marianModels[id] = it }
        }
        return loaded.translate(text, ensureActive)
    }

    @Synchronized
    override fun close() {
        sessions.values.forEach { it.close() }
        sessions.clear()
        marianModels.values.forEach { it.close() }
        marianModels.clear()
    }

    private fun loadMarian(id: String, directory: File, metadata: MarianPack): LoadedMarian {
        val started = System.nanoTime()
        require(android.os.Build.VERSION.SDK_INT >= metadata.minAndroidApi && android.os.Build.SUPPORTED_ABIS.any { it in metadata.supportedAbis }) {
            "Installed pack is incompatible with this device"
        }
        val tokenizer = com.translatescreen.model.MarianTokenizer(
            File(directory, "source.spm").readBytes(),
            File(directory, "vocab.json").readBytes(),
        )
        val config = MarianConfig.load(directory)
        require(config.eosTokenId == tokenizer.eosTokenId && config.vocabSize >= tokenizer.unknownTokenId) {
            "Tokenizer and model config disagree"
        }
        val translator = MarianTranslator(
            packDir = directory,
            tokenizer = tokenizer,
            config = config,
            lengthPenalty = metadata.lengthPenalty,
            noRepeatNgram = metadata.noRepeatNgramSize,
        )
        telemetry.stage("modelInitialization", (System.nanoTime() - started).coerceAtLeast(0) / 1_000_000)
        val backend = "ONNX Runtime CPU · MarianMT int8 beam=${metadata.numBeams} · " +
            "NNAPI evaluated and not used: dynamic KV-cache shapes recompile per step and " +
            "MatMulInteger coverage is driver-dependent"
        backendIssue = null
        return LoadedMarian(metadata, translator, backend)
    }

    private inner class LoadedMarian(
        private val metadata: MarianPack,
        private val translator: MarianTranslator,
        val backend: String,
    ) : Closeable {
        val fingerprint: String = metadata.files.joinToString(":") { "${it.name}:${it.sha256}" } + ":${metadata.version}"

        fun translate(text: String, ensureActive: () -> Unit): String {
            ensureActive()
            val result = translator.translate(text)
            telemetry.stage("mtEncode", result.encodeMs)
            telemetry.stage("mtBeam", result.beamMs)
            telemetry.stage("mtTokens", result.outputTokens.toLong())
            return result.text
        }

        override fun close() { translator.close() }
    }

    private fun load(id: String): LoadedModel {
        val started = System.nanoTime()
        val directory = packs.packDirectory(id) ?: throw MissingLanguagePackException("?", "?")
        val metadata = InstalledPack.parse(JSONObject(File(directory, "pack.json").readText()))
        require(android.os.Build.VERSION.SDK_INT >= metadata.minAndroidApi && android.os.Build.SUPPORTED_ABIS.any { it in metadata.supportedAbis }) { "Installed pack is incompatible with this device" }
        val vocabulary = File(directory, "vocab.txt").readLines(Charsets.UTF_8)
        require(vocabulary.isNotEmpty() && vocabulary.size <= 2_000_000) { "Invalid model vocabulary" }
        require(maxOf(metadata.bosTokenId, metadata.eosTokenId, metadata.unknownTokenId) < vocabulary.size) { "Vocabulary IDs are invalid" }
        val tokenIds = HashMap<String, Int>(vocabulary.size)
        vocabulary.forEachIndexed { index, token ->
            require(tokenIds.put(token, index) == null) { "Vocabulary contains duplicate tokens" }
        }
        val direction = tokenIds[metadata.directionToken] ?: error("Pack direction token is missing from vocabulary")
        val modelFile = File(directory, "model.onnx")
        val handle = createSession(modelFile)
        try {
            require(metadata.inputIdsName in handle.session.inputNames && metadata.attentionMaskName in handle.session.inputNames) { "Model inputs do not match pack metadata" }
            require(metadata.outputLogitsName in handle.session.outputNames) { "Model output does not match pack metadata" }
            val loaded = LoadedModel(metadata, tokenIds, vocabulary, direction, handle.session, environment, handle.options, handle.backend)
            telemetry.stage("modelInitialization", (System.nanoTime() - started).coerceAtLeast(0) / 1_000_000)
            return loaded
        } catch (error: Throwable) {
            handle.close()
            throw error
        }
    }

    private data class SessionHandle(val session: OrtSession, val options: OrtSession.SessionOptions, val backend: String) : Closeable {
        override fun close() { try { session.close() } finally { options.close() } }
    }

    private fun createSession(model: File): SessionHandle {
        val supportsNnapi = android.os.Build.VERSION.SDK_INT >= 27 &&
            appContext.packageManager.hasSystemFeature("android.hardware.neuralnetworks")
        var failure: String? = null
        if (supportsNnapi) {
            val options = OrtSession.SessionOptions()
            try {
                options.addNnapi()
                val session = environment.createSession(model.absolutePath, options)
                backendIssue = null
                return SessionHandle(session, options, "ONNX Runtime NNAPI requested; unsupported graph nodes may execute on CPU")
            } catch (error: Exception) {
                options.close()
                failure = "NNAPI session initialization failed: ${(error.message ?: error.javaClass.simpleName).take(140)}"
            } catch (error: LinkageError) {
                options.close()
                failure = "NNAPI provider unavailable: ${(error.message ?: error.javaClass.simpleName).take(140)}"
            }
        } else {
            failure = "NNAPI feature not reported by this device; using CPU"
        }
        val options = OrtSession.SessionOptions()
        try {
            val session = environment.createSession(model.absolutePath, options)
            backendIssue = failure
            return SessionHandle(session, options, "ONNX Runtime CPU · fallback reason: ${failure ?: "NNAPI unavailable"}")
        } catch (error: Throwable) {
            options.close()
            throw error
        }
    }

    private class LoadedModel(
        private val metadata: InstalledPack,
        private val tokenIds: Map<String, Int>,
        private val vocabulary: List<String>,
        private val directionId: Int,
        private val session: OrtSession,
        private val environment: OrtEnvironment,
        private val sessionOptions: OrtSession.SessionOptions,
        val backend: String
    ) : Closeable {
        val fingerprint = "${metadata.modelSha256}:${metadata.vocabSha256}:${metadata.version}"

        fun translate(text: String, ensureActive: () -> Unit): String {
            ensureActive()
            val words = tokenize(text)
            val prompt = ArrayList<Long>(words.size + 2)
            prompt += metadata.bosTokenId.toLong()
            prompt += directionId.toLong()
            words.forEach { prompt += it.toLong() }
            require(prompt.size <= 512) { "Input text exceeds the model context window" }
            val generated = ArrayList<Int>()
            repeat(metadata.maxNewTokens) {
                ensureActive()
                val ids = LongArray(prompt.size + generated.size)
                prompt.forEachIndexed { i, id -> ids[i] = id }
                generated.forEachIndexed { i, id -> ids[prompt.size + i] = id.toLong() }
                val mask = LongArray(ids.size) { 1L }
                val input = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong()))
                val attention = OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), longArrayOf(1, mask.size.toLong()))
                val result = try {
                    session.run(mapOf(metadata.inputIdsName to input, metadata.attentionMaskName to attention))
                } finally { input.close(); attention.close() }
                val tensor = result.get(metadata.outputLogitsName).orElseThrow { IllegalStateException("Model did not return logits") } as? OnnxTensor
                    ?: run { result.close(); error("Model output is not a tensor") }
                val next = try { nextToken(tensor, ids.size, vocabulary.size) } finally { tensor.close(); result.close() }
                if (next == metadata.eosTokenId) return decode(generated)
                if (next !in vocabulary.indices) error("Model generated an invalid token id")
                generated += next
            }
            return decode(generated)
        }

        private fun tokenize(input: String): List<Int> {
            val tokens = mutableListOf<Int>()
            val normalized = Normalizer.normalize(input, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            val words = splitWords(normalized)
            for (word in words) {
                if (word.length > 100) { tokens += metadata.unknownTokenId; continue }
                var start = 0
                val pieces = mutableListOf<Int>()
                var failed = false
                while (start < word.length) {
                    var end = word.length
                    var found: Int? = null
                    while (end > start) {
                        val raw = word.substring(start, end)
                        val candidate = if (start == 0) raw else "##$raw"
                        found = tokenIds[candidate]
                        if (found != null) break
                        end--
                    }
                    if (found == null) { failed = true; break }
                    pieces += found
                    start = end
                }
                if (failed) tokens += metadata.unknownTokenId else tokens += pieces
            }
            return tokens
        }

        private fun splitWords(input: String): List<String> {
            val out = mutableListOf<String>(); val current = StringBuilder()
            fun flush() { if (current.isNotEmpty()) { out += current.toString(); current.clear() } }
            for (cp in input.codePoints().toArray()) {
                val type = Character.getType(cp)
                val ch = String(Character.toChars(cp))
                val isCjk = cp in 0x3400..0x9fff || cp in 0xf900..0xfaff || cp in 0x20000..0x2fa1f
                val punctuation = type == Character.CONNECTOR_PUNCTUATION.toInt() || type == Character.DASH_PUNCTUATION.toInt() || type == Character.START_PUNCTUATION.toInt() || type == Character.END_PUNCTUATION.toInt() || type == Character.OTHER_PUNCTUATION.toInt() || type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() || type == Character.FINAL_QUOTE_PUNCTUATION.toInt()
                when {
                    Character.isWhitespace(cp) -> flush()
                    isCjk -> { flush(); out += ch }
                    punctuation -> { flush(); out += ch }
                    else -> current.append(ch)
                }
            }
            flush(); return out
        }

        private fun decode(ids: List<Int>): String {
            val out = StringBuilder()
            for (id in ids) {
                val token = vocabulary.getOrNull(id) ?: continue
                if (token.startsWith("##")) out.append(token.removePrefix("##"))
                else if (token.length == 1 && isPunctuation(token)) out.append(token)
                else {
                    if (out.isNotEmpty() && !isCjk(token.firstOrNull())) out.append(' ')
                    out.append(token)
                }
            }
            return out.toString().trim()
        }

        private fun isPunctuation(token: String) = token.codePointAt(0).let { Character.getType(it) in setOf(Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(), Character.OTHER_PUNCTUATION.toInt()) }
        private fun isCjk(c: Char?) = c != null && (c.code in 0x3400..0x9fff || c.code in 0xf900..0xfaff)

        private fun nextToken(tensor: OnnxTensor, sequenceLength: Int, vocabSize: Int): Int {
            val info = tensor.info
            val shape = info.shape
            require(shape.isNotEmpty() && shape.last() == vocabSize.toLong()) { "Unexpected logits tensor shape" }
            val rowOffset = when {
                shape.size == 2 && shape[0] == 1L -> 0
                shape.size == 3 && shape[0] == 1L && shape[1] >= sequenceLength -> (sequenceLength - 1) * vocabSize
                else -> error("Expected [1, sequence, vocabulary] logits")
            }
            val values = tensor.floatBuffer
            require(values.remaining() >= rowOffset + vocabSize) { "Logits tensor is truncated" }
            var best = 0; var bestScore = Float.NEGATIVE_INFINITY
            for (i in 0 until vocabSize) {
                val score = values.get(rowOffset + i)
                if (score > bestScore) { best = i; bestScore = score }
            }
            require(bestScore.isFinite()) { "Model returned non-finite logits" }
            return best
        }

        override fun close() {
            try { session.close() } finally { sessionOptions.close() }
        }
    }
}
