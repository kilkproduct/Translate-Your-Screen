package com.translatescreen.model

import org.json.JSONObject

/**
 * Tokenizer for the MarianMT `mt-zh-en` pack — the exact path HuggingFace's
 * `MarianTokenizer` implements for this model:
 *
 *  - encode: SentencePiece source model (nmt_nfkc + unigram) → piece strings →
 *    shared `vocab.json` ids, then `build_inputs_with_special_tokens` appends
 *    `eos_token_id` to the encoder input (Marian trains sources with `</s>`).
 *    There is NO Moses normalization in this path.
 *  - decode: vocab ids → inverse `vocab.json` pieces → U+2581 becomes a plain
 *    space, then the string is stripped.
 */
internal class MarianTokenizer(
    sourceModelBytes: ByteArray,
    vocabJsonBytes: ByteArray,
) {
    private val source = SentencePieceModel(sourceModelBytes)
    private val idToToken: Array<String>
    private val tokenToId: Map<String, Int>

    val unknownTokenId: Int
    val eosTokenId: Int
    val padTokenId: Int

    /** Encoder inputs longer than this (including the appended eos) are cut. */
    val maxSourceTokens: Int = 512

    init {
        val json = JSONObject(vocabJsonBytes.toString(Charsets.UTF_8))
        val keys = json.keys()
        var maxId = -1
        val pairs = ArrayList<Pair<String, Int>>(65_000)
        while (keys.hasNext()) {
            val token = keys.next()
            val id = json.getInt(token)
            require(id >= 0) { "vocab.json contains a negative id" }
            pairs.add(token to id)
            if (id > maxId) maxId = id
        }
        require(pairs.isNotEmpty() && maxId >= 1) { "vocab.json is empty" }
        idToToken = Array(maxId + 1) { "" }
        val reverse = HashMap<String, Int>(pairs.size * 2)
        for ((token, id) in pairs) {
            require(idToToken[id].isEmpty()) { "vocab.json contains duplicate id $id" }
            idToToken[id] = token
            reverse[token] = id
        }
        tokenToId = reverse
        unknownTokenId = reverse["<unk>"] ?: 1
        eosTokenId = reverse["</s>"] ?: 0
        padTokenId = reverse["<pad>"] ?: (maxId)
        require(idToToken.all { it.isNotEmpty() }) { "vocab.json has gaps in its id space" }
    }

    /**
     * Encodes source text into the model's input id sequence, appending the
     * eos token exactly like `build_inputs_with_special_tokens`.
     */
    fun encodeSource(text: String): IntArray {
        val spmIds = source.encode(text)
        val usable = minOf(spmIds.size, maxSourceTokens - 1)
        val out = IntArray(usable + 1)
        for (i in 0 until usable) {
            out[i] = tokenToId[source.piece(spmIds[i])] ?: unknownTokenId
        }
        out[usable] = eosTokenId
        return out
    }

    /** Maps raw vocab ids back to text (caller has already dropped EOS/PAD). */
    fun decode(ids: IntArray): String {
        val sb = StringBuilder(ids.size * 4)
        for (id in ids) {
            if (id < 0 || id >= idToToken.size) continue
            sb.append(idToToken[id])
        }
        return sb.toString().replace(LOWER_ONE_EIGHT_BLOCK, ' ').trim()
    }

    /** Normalized source text — exposed for diagnostics and tests. */
    fun normalize(text: String): String = source.normalize(text)

    /** SentencePiece piece strings for [text] — exposed for tests. */
    fun sourcePieces(text: String): List<String> =
        source.encode(text).map { source.piece(it) }

    private companion object {
        const val LOWER_ONE_EIGHT_BLOCK = '\u2581'
    }
}
