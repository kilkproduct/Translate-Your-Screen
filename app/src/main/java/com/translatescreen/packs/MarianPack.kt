package com.translatescreen.packs

import org.json.JSONArray
import org.json.JSONObject

/** One validated file inside an installed MarianMT pack. */
internal data class MarianPackFile(val name: String, val bytes: Long, val sha256: String)

/**
 * Metadata for the `tys-marian-mt-v1` pack format — MarianMT ONNX exports
 * (opus-mt style) with SentencePiece tokenization. Unlike the legacy
 * `tys-causal-wordpiece-onnx-v1` contract, the release archive ships only the
 * model directory (config.json + ONNX graphs + vocab + spm); `pack.json` is
 * synthesized by the importer after validating the real contents.
 */
internal data class MarianPack(
    val id: String,
    val source: String,
    val target: String,
    val version: String,
    val displayName: String,
    val files: List<MarianPackFile>,
    val modelBytes: Long,
    val maxWorkingSetBytes: Long,
    val numBeams: Int,
    val maxNewTokens: Int,
    val lengthPenalty: Double,
    val noRepeatNgramSize: Int,
    val minAndroidApi: Int,
    val supportedAbis: List<String>,
    val runtimeName: String,
    val runtimeMinVersion: String,
) {
    val totalBytes: Long get() = files.sumOf { it.bytes }

    companion object {
        const val FORMAT = "tys-marian-mt-v1"
        const val RUNTIME_NAME = "onnxruntime-android"
        const val RUNTIME_MIN_VERSION = "1.20.0"

        /**
         * Shipping decoding parameters, pinned against the verified Python
         * reference: length penalty 1.0 (HF generation_config default) and a
         * 3-gram repeat ban as a safety net on top of HF-exact beam search.
         */
        const val LENGTH_PENALTY_DEFAULT = 1.0
        const val NO_REPEAT_NGRAM_DEFAULT = 3

        /** Exact file set of the reference `mt-zh-en.zip` model directory. */
        val REQUIRED_FILES = listOf(
            "config.json",
            "generation_config.json",
            "vocab.json",
            "source.spm",
            "target.spm",
            "encoder_model_int8.onnx",
            "decoder_model_int8.onnx",
            "decoder_with_past_model_int8.onnx",
        )

        val ONNX_FILES = listOf(
            "encoder_model_int8.onnx",
            "decoder_model_int8.onnx",
            "decoder_with_past_model_int8.onnx",
        )

        /**
         * Stable content version: the first 12 hex characters of SHA-256 over
         * the ASCII SHA-256 digests of every file, ordered by file name.
         * `scripts/build-pack-index.py` (the release publisher) computes the
         * identical value for packs-index.json; `MarianPackVersionTest` pins
         * the shared vector.
         */
        fun deriveVersion(files: List<MarianPackFile>): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            files.sortedBy { it.name }.forEach { digest.update(it.sha256.toByteArray(Charsets.US_ASCII)) }
            return digest.digest().joinToString("") { "%02x".format(it) }.substring(0, 12)
        }

        fun parse(json: JSONObject): MarianPack {
            require(json.getString("format") == FORMAT) { "Unsupported model format" }
            val runtime = json.getJSONObject("runtime")
            val filesJson = json.getJSONArray("files")
            val abisJson = json.getJSONArray("supportedAbis")
            val files = (0 until filesJson.length()).map { index ->
                val entry = filesJson.getJSONObject(index)
                MarianPackFile(
                    name = entry.getString("name"),
                    bytes = entry.getLong("bytes"),
                    sha256 = entry.getString("sha256").lowercase(),
                )
            }
            val pack = MarianPack(
                id = json.getString("id"),
                source = json.getString("source"),
                target = json.getString("target"),
                version = json.getString("version"),
                displayName = json.getString("displayName"),
                files = files,
                modelBytes = json.getLong("modelBytes"),
                maxWorkingSetBytes = json.getLong("maxWorkingSetBytes"),
                numBeams = json.getInt("numBeams"),
                maxNewTokens = json.getInt("maxNewTokens"),
                lengthPenalty = json.getDouble("lengthPenalty"),
                noRepeatNgramSize = json.getInt("noRepeatNgramSize"),
                minAndroidApi = json.getInt("minAndroidApi"),
                supportedAbis = (0 until abisJson.length()).map { abisJson.getString(it) },
                runtimeName = runtime.getString("name"),
                runtimeMinVersion = runtime.getString("minVersion"),
            )
            require(validId(pack.id) && validPair(pack.source, pack.target)) { "Invalid pack identity" }
            require(pack.version.isNotBlank() && pack.version.length <= 64) { "Invalid pack version" }
            require(pack.displayName.isNotBlank() && pack.displayName.length <= 120) { "Invalid display name" }
            val names = files.map { it.name }
            require(names.size == REQUIRED_FILES.size && names.toSet() == REQUIRED_FILES.toSet()) {
                "Marian pack must contain exactly ${REQUIRED_FILES.joinToString()}"
            }
            for (file in files) {
                require(file.bytes > 0 && file.bytes <= 512L * 1024 * 1024) { "Invalid size for ${file.name}" }
                require(file.sha256.matches(Regex("[a-f0-9]{64}"))) { "Invalid SHA-256 for ${file.name}" }
            }
            val totalOnnx = files.filter { it.name in ONNX_FILES }.sumOf { it.bytes }
            require(pack.modelBytes == totalOnnx) { "modelBytes does not match the ONNX graph sizes" }
            require(pack.modelBytes in 1..(512L * 1024 * 1024)) { "Invalid model size" }
            require(pack.maxWorkingSetBytes in pack.modelBytes..(768L * 1024 * 1024)) {
                "Declared working set exceeds the app budget"
            }
            require(pack.numBeams in 1..16 && pack.maxNewTokens in 1..512) { "Invalid generation limits" }
            require(pack.lengthPenalty in 0.1..5.0 && pack.noRepeatNgramSize in 0..8) { "Invalid decoding parameters" }
            require(pack.minAndroidApi >= 26) { "Unsupported minimum API" }
            require(pack.supportedAbis.isNotEmpty() && pack.supportedAbis.all { it in setOf("arm64-v8a", "x86_64") }) {
                "Unsupported ABI list"
            }
            require(pack.runtimeName == RUNTIME_NAME && pack.runtimeMinVersion == RUNTIME_MIN_VERSION) {
                "Unsupported inference runtime requirement"
            }
            return pack
        }

        /** Builds the pack.json body for a freshly validated import. */
        fun synthesize(
            id: String,
            source: String,
            target: String,
            version: String,
            displayName: String,
            files: List<MarianPackFile>,
            modelBytes: Long,
            maxWorkingSetBytes: Long,
            numBeams: Int,
            maxNewTokens: Int,
            lengthPenalty: Double,
            noRepeatNgramSize: Int,
        ): JSONObject {
            val filesJson = JSONArray()
            for (file in files.sortedBy { it.name }) {
                filesJson.put(
                    JSONObject()
                        .put("name", file.name)
                        .put("bytes", file.bytes)
                        .put("sha256", file.sha256)
                )
            }
            return JSONObject()
                .put("format", FORMAT)
                .put("id", id)
                .put("source", source)
                .put("target", target)
                .put("version", version)
                .put("displayName", displayName)
                .put("files", filesJson)
                .put("modelBytes", modelBytes)
                .put("maxWorkingSetBytes", maxWorkingSetBytes)
                .put("numBeams", numBeams)
                .put("maxNewTokens", maxNewTokens)
                .put("lengthPenalty", lengthPenalty)
                .put("noRepeatNgramSize", noRepeatNgramSize)
                .put("minAndroidApi", 26)
                .put("supportedAbis", JSONArray(listOf("arm64-v8a", "x86_64")))
                .put("dependencies", JSONArray())
                .put(
                    "runtime",
                    JSONObject().put("name", RUNTIME_NAME).put("minVersion", RUNTIME_MIN_VERSION)
                )
        }
    }
}
