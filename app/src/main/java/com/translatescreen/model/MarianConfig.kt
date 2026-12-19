package com.translatescreen.model

import org.json.JSONObject
import java.io.File

/**
 * Parsed `config.json` + `generation_config.json` of a MarianMT ONNX export.
 * Values are validated against what the ONNX graphs actually implement.
 */
internal data class MarianConfig(
    val vocabSize: Int,
    val decoderStartTokenId: Int,
    val eosTokenId: Int,
    val padTokenId: Int,
    val numBeams: Int,
    val maxLength: Int,
    val badWordIds: List<IntArray>,
    val modelType: String,
) {
    companion object {
        fun load(packDir: File): MarianConfig {
            val config = JSONObject(File(packDir, "config.json").readText(Charsets.UTF_8))
            val generation = JSONObject(File(packDir, "generation_config.json").readText(Charsets.UTF_8))
            val modelType = config.optString("model_type", "")
            require(modelType == "marian" || modelType == "opus-mt" || config.has("decoder_start_token_id")) {
                "config.json does not describe a MarianMT model"
            }
            val vocabSize = config.getInt("vocab_size")
            require(vocabSize in 1_000..1_000_000) { "config.json vocab_size is implausible" }
            val decoderStart = config.getInt("decoder_start_token_id")
            val eos = config.getInt("eos_token_id")
            val pad = config.getInt("pad_token_id")
            require(decoderStart in 0 until vocabSize && eos in 0 until vocabSize && pad in 0 until vocabSize) {
                "config.json token ids are out of range"
            }
            val numBeams = generation.optInt("num_beams", 1)
            val maxLength = generation.optInt("max_length", 512)
            require(numBeams in 1..16) { "generation_config num_beams is unsupported" }
            require(maxLength in 1..2048) { "generation_config max_length is unsupported" }
            val bad = ArrayList<IntArray>()
            val badWords = generation.optJSONArray("bad_words_ids")
            if (badWords != null) {
                for (i in 0 until badWords.length()) {
                    val inner = badWords.getJSONArray(i)
                    val ids = IntArray(inner.length()) { inner.getInt(it) }
                    require(ids.isNotEmpty()) { "bad_words_ids contains an empty entry" }
                    bad.add(ids)
                }
            }
            return MarianConfig(
                vocabSize = vocabSize,
                decoderStartTokenId = decoderStart,
                eosTokenId = eos,
                padTokenId = pad,
                numBeams = numBeams,
                maxLength = maxLength,
                badWordIds = bad,
                modelType = modelType.ifEmpty { "marian" },
            )
        }
    }
}
