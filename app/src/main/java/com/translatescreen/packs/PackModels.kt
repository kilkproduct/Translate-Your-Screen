package com.translatescreen.packs

import org.json.JSONObject

data class PackEntry(
    val id: String,
    val source: String,
    val target: String,
    val version: String,
    val assetName: String,
    val sha256: String,
    val bytes: Long,
    val url: String
) {
    companion object {
        fun parse(json: JSONObject): PackEntry {
            val entry = PackEntry(
                id = json.getString("id"), source = json.getString("source"), target = json.getString("target"),
                version = json.getString("version"), assetName = json.getString("assetName"),
                sha256 = json.getString("sha256").lowercase(), bytes = json.getLong("bytes"), url = json.getString("url")
            )
            require(validId(entry.id)) { "Invalid pack identifier" }
            require(validPair(entry.source, entry.target)) { "Unsupported language pair" }
            require(entry.version.isNotBlank() && entry.version.length <= 64) { "Invalid pack version" }
            require(entry.sha256.matches(Regex("[a-f0-9]{64}"))) { "Invalid SHA-256" }
            require(entry.bytes in 1..(2L * 1024 * 1024 * 1024)) { "Pack size is outside supported limits" }
            require(isReleaseHost(entry.url)) { "Pack URL is not an approved HTTPS release host" }
            require(entry.assetName.isNotBlank() && entry.assetName.length <= 200 && !entry.assetName.contains('/') && !entry.assetName.contains('\\')) { "Invalid asset name" }
            return entry
        }
    }
}

internal data class InstalledPack(
    val id: String,
    val source: String,
    val target: String,
    val version: String,
    val modelSha256: String,
    val vocabSha256: String,
    val modelBytes: Long,
    val vocabBytes: Long,
    val maxWorkingSetBytes: Long,
    val directionToken: String,
    val bosTokenId: Int,
    val eosTokenId: Int,
    val unknownTokenId: Int,
    val maxNewTokens: Int,
    val inputIdsName: String,
    val attentionMaskName: String,
    val outputLogitsName: String,
    val runtimeName: String,
    val runtimeMinVersion: String,
    val minAndroidApi: Int,
    val supportedAbis: List<String>,
    val dependencies: List<String>
) {
    companion object {
        fun parse(json: JSONObject): InstalledPack {
            require(json.getString("format") == "tys-causal-wordpiece-onnx-v1") { "Unsupported model format" }
            val runtime = json.getJSONObject("runtime")
            val abisJson = json.getJSONArray("supportedAbis")
            val dependenciesJson = json.getJSONArray("dependencies")
            val p = InstalledPack(
                id = json.getString("id"), source = json.getString("source"), target = json.getString("target"), version = json.getString("version"),
                modelSha256 = json.getString("modelSha256").lowercase(), vocabSha256 = json.getString("vocabSha256").lowercase(),
                modelBytes = json.getLong("modelBytes"), vocabBytes = json.getLong("vocabBytes"), maxWorkingSetBytes = json.getLong("maxWorkingSetBytes"), directionToken = json.getString("directionToken"),
                bosTokenId = json.getInt("bosTokenId"), eosTokenId = json.getInt("eosTokenId"), unknownTokenId = json.getInt("unknownTokenId"), maxNewTokens = json.getInt("maxNewTokens"),
                inputIdsName = json.optString("inputIdsName", "input_ids"), attentionMaskName = json.optString("attentionMaskName", "attention_mask"), outputLogitsName = json.optString("outputLogitsName", "logits"),
                runtimeName = runtime.getString("name"), runtimeMinVersion = runtime.getString("minVersion"), minAndroidApi = json.getInt("minAndroidApi"),
                supportedAbis = (0 until abisJson.length()).map { abisJson.getString(it) },
                dependencies = (0 until dependenciesJson.length()).map { dependenciesJson.getString(it) }
            )
            require(validId(p.id) && validPair(p.source, p.target) && p.version.isNotBlank()) { "Invalid pack identity" }
            require(p.modelSha256.matches(Regex("[a-f0-9]{64}")) && p.vocabSha256.matches(Regex("[a-f0-9]{64}"))) { "Invalid model integrity metadata" }
            require(p.modelBytes in 1..(512L * 1024 * 1024) && p.vocabBytes in 1..(64L * 1024 * 1024)) { "Invalid model resource size" }
            require(p.maxWorkingSetBytes in p.modelBytes..(768L * 1024 * 1024)) { "Declared model working set exceeds the app budget" }
            require(p.bosTokenId >= 0 && p.eosTokenId >= 0 && p.unknownTokenId >= 0 && p.maxNewTokens in 1..256) { "Invalid token limits" }
            require(p.directionToken.isNotBlank() && p.inputIdsName.isNotBlank() && p.attentionMaskName.isNotBlank() && p.outputLogitsName.isNotBlank()) { "Invalid ONNX graph names" }
            require(p.runtimeName == "onnxruntime-android" && p.runtimeMinVersion == "1.20.0") { "Unsupported inference runtime requirement" }
            require(p.minAndroidApi >= 26 && p.supportedAbis.isNotEmpty() && p.supportedAbis.all { it in setOf("arm64-v8a", "x86_64") }) { "Unsupported platform compatibility" }
            require(p.dependencies.isEmpty()) { "This application version does not resolve pack-to-pack dependencies" }
            return p
        }
    }
}

data class PackStatus(
    val id: String,
    val source: String,
    val target: String,
    val version: String,
    val storageBytes: Long,
    val format: String = "tys-causal-wordpiece-onnx-v1",
    val displayName: String? = null,
)

internal fun validId(id: String) = id.matches(Regex("[a-z0-9][a-z0-9-]{1,63}"))
internal fun validPair(source: String, target: String) = "$source-$target" in setOf("zh-en", "en-zh", "es-zh")
private fun isReleaseHost(address: String): Boolean = runCatching {
    val uri = java.net.URI(address)
    val host = uri.host ?: return@runCatching false
    uri.scheme == "https" && (uri.port == -1 || uri.port == 443) && host.lowercase() in setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")
}.getOrDefault(false)
