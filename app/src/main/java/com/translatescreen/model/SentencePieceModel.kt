package com.translatescreen.model

/*
 * Ported from Google SentencePiece (https://github.com/google/sentencepiece),
 * Apache License 2.0, Copyright 2017 Google Inc. See licenses/NOTICE.md and
 * licenses/sentencepiece-Apache-2.0.txt.
 */

/**
 * SentencePiece UNIGRAM model loader + encoder.
 *
 * Parses the subset of `ModelProto` the runtime needs directly from the
 * protobuf wire format (no codegen dependency), then runs the reference
 * normalizer and the `EncodeOptimized` Viterbi path from
 * `sentencepiece/src/unigram_model.cc`.
 *
 * Returned ids are SentencePiece piece ids; mapping to the Marian vocabulary
 * happens in [MarianTokenizer] through vocab.json.
 */
internal class SentencePieceModel(modelBytes: ByteArray) {
    val pieces: List<String>
    val scores: FloatArray
    val types: IntArray

    private val pieceToId: Map<String, Int>
    private val unkId: Int
    private val minScore: Float
    private val normalizer: SentencePieceNormalizer
    private val trie: PieceTrie

    init {
        val parsed = parseModelProto(modelBytes)
        pieces = parsed.pieces
        require(pieces.size > 1) { "SentencePiece model has no pieces" }
        require(pieces.all { it.isNotEmpty() }) { "SentencePiece model contains an empty piece" }
        scores = FloatArray(pieces.size) { parsed.scores[it] }
        types = IntArray(pieces.size) { parsed.types[it] }
        pieceToId = HashMap(pieces.size * 2)
        pieces.forEachIndexed { index, piece -> pieceToId.putIfAbsent(piece, index) }
        unkId = pieces.indexOf("<unk>").takeIf { it >= 0 } ?: 0
        var min = Float.MAX_VALUE
        for (i in scores.indices) {
            require(!scores[i].isNaN() && !scores[i].isInfinite()) { "SentencePiece score is NaN or Inf" }
            if (types[i] == TYPE_NORMAL && scores[i] < min) min = scores[i]
        }
        require(min < Float.MAX_VALUE) { "SentencePiece model has no normal pieces" }
        minScore = min
        normalizer = SentencePieceNormalizer(
            precompiledCharsmap = parsed.charsmap,
            addDummyPrefix = parsed.addDummyPrefix,
            removeExtraWhitespaces = parsed.removeExtraWhitespaces,
            escapeWhitespaces = parsed.escapeWhitespaces,
            treatWhitespaceAsSuffix = parsed.treatWhitespaceAsSuffix,
        )
        // The unigram trie is not part of the model file: sentencepiece
        // builds it from the piece strings at load (unigram_model.cc BuildTrie).
        trie = PieceTrie.build(pieces)
    }

    /** Normalizes [text] the way the reference `SentencePieceProcessor` does. */
    fun normalize(text: String): String = normalizer.normalize(text)

    /** Encodes normalized text into SentencePiece piece ids (`EncodeOptimized`). */
    fun encodeNormalized(normalized: String): IntArray {
        val bytes = normalized.toByteArray(Charsets.UTF_8)
        val size = bytes.size
        if (size == 0) return IntArray(0)

        val bestScore = FloatArray(size + 1)
        val bestStart = IntArray(size + 1) { -1 }
        val bestId = IntArray(size + 1) { -1 }
        val unkScore = minScore - UNK_PENALTY

        var startsAt = 0
        var maxFrontier = 0
        while (startsAt < size) {
            val walk = TrieWalk(0, startsAt)
            var scoreTillHere = bestScore[startsAt]
            if (scoreTillHere < -SCORE_RESET || scoreTillHere > SCORE_RESET) {
                val offset = scoreTillHere
                var i = startsAt
                while (i <= maxFrontier) {
                    if (i == startsAt || bestStart[i] != -1) bestScore[i] -= offset
                    i++
                }
                scoreTillHere = 0f
            }
            var hasSingleNode = false
            val mblen = minOf(SentencePieceNormalizer.oneCharLen(bytes[startsAt]), size - startsAt)
            while (walk.keyPos < size) {
                val ret = trie.traverse(bytes, walk, walk.keyPos + 1)
                if (ret == -2) break
                if (ret >= 0 && ret < pieces.size) {
                    if (types[ret] == TYPE_UNUSED) continue
                    if (walk.keyPos > maxFrontier) maxFrontier = walk.keyPos
                    val length = walk.keyPos - startsAt
                    val pieceScore =
                        if (types[ret] == TYPE_USER_DEFINED) 0.1f * (length - 1) else scores[ret]
                    val candidate = pieceScore + scoreTillHere
                    if (bestStart[walk.keyPos] == -1 || candidate > bestScore[walk.keyPos]) {
                        bestScore[walk.keyPos] = candidate
                        bestStart[walk.keyPos] = startsAt
                        bestId[walk.keyPos] = ret
                    }
                    if (!hasSingleNode && length == mblen) hasSingleNode = true
                }
            }
            if (!hasSingleNode) {
                if (startsAt + mblen > maxFrontier) maxFrontier = startsAt + mblen
                val candidate = unkScore + scoreTillHere
                val at = startsAt + mblen
                if (bestStart[at] == -1 || candidate > bestScore[at]) {
                    bestScore[at] = candidate
                    bestStart[at] = startsAt
                    bestId[at] = unkId
                }
            }
            startsAt += mblen
        }

        val ids = IntArray(size)
        var count = 0
        var endsAt = size
        while (endsAt > 0) {
            val start = bestStart[endsAt]
            require(start >= 0 && start < endsAt) { "SentencePiece lattice has no path to the start" }
            ids[count++] = bestId[endsAt]
            endsAt = start
        }
        // Backtracking visits nodes from the end; reverse in place.
        for (i in 0 until count / 2) {
            val tmp = ids[i]; ids[i] = ids[count - 1 - i]; ids[count - 1 - i] = tmp
        }
        return ids.copyOf(count)
    }

    /** Convenience: normalize + encode in one step. */
    fun encode(text: String): IntArray = encodeNormalized(normalize(text))

    fun piece(id: Int): String = pieces[id]

    private class ParsedModel(
        val pieces: List<String>,
        val scores: FloatArray,
        val types: IntArray,
        val charsmap: ByteArray,
        val addDummyPrefix: Boolean,
        val removeExtraWhitespaces: Boolean,
        val escapeWhitespaces: Boolean,
        val treatWhitespaceAsSuffix: Boolean,
    )

    private companion object {
        // ModelProto.SentencePiece.Type: NORMAL=1 UNKNOWN=2 CONTROL=3 UNUSED=4 USER_DEFINED=5
        const val TYPE_NORMAL = 1
        const val TYPE_USER_DEFINED = 5
        const val TYPE_UNUSED = 4
        const val UNK_PENALTY = 10.0f
        const val SCORE_RESET = 100000.0f

        fun parseModelProto(data: ByteArray): ParsedModel {
            val pieceList = ArrayList<String>(32768)
            val scoreList = ArrayList<Float>(32768)
            val typeList = ArrayList<Int>(32768)
            var charsmap = ByteArray(0)
            var addDummyPrefix = true
            var removeExtraWhitespaces = true
            var escapeWhitespaces = true
            var treatWhitespaceAsSuffix = false

            val reader = ProtoReader(data)
            while (!reader.atEnd()) {
                val (field, wire) = reader.readTag()
                when {
                    field == 1 && wire == WIRE_LEN -> reader.readLengthDelimited { bytes ->
                        val piece = StringBuilder()
                        var score = 0f
                        var type = 1
                        val inner = ProtoReader(bytes)
                        while (!inner.atEnd()) {
                            val (f, w) = inner.readTag()
                            when {
                                f == 1 && w == WIRE_LEN -> piece.append(inner.readLengthDelimitedBytes().toString(Charsets.UTF_8))
                                f == 2 && w == WIRE_FIXED32 -> score = Float.fromBits(inner.readFixed32())
                                f == 3 && w == WIRE_VARINT -> type = inner.readVarint().toInt()
                                else -> inner.skip(w)
                            }
                        }
                        pieceList.add(piece.toString())
                        scoreList.add(score)
                        typeList.add(type)
                    }
                    field == 3 && wire == WIRE_LEN -> reader.readLengthDelimited { bytes ->
                        // NormalizerSpec: 1=name, 2=precompiled_charsmap,
                        // 3/4/5=add_dummy_prefix / remove_extra_whitespaces /
                        // escape_whitespaces (bools, default true).
                        val inner = ProtoReader(bytes)
                        while (!inner.atEnd()) {
                            val (f, w) = inner.readTag()
                            when {
                                f == 2 && w == WIRE_LEN -> charsmap = inner.readLengthDelimitedBytes()
                                f == 3 && w == WIRE_VARINT -> addDummyPrefix = inner.readVarint() != 0L
                                f == 4 && w == WIRE_VARINT -> removeExtraWhitespaces = inner.readVarint() != 0L
                                f == 5 && w == WIRE_VARINT -> escapeWhitespaces = inner.readVarint() != 0L
                                else -> inner.skip(w)
                            }
                        }
                    }
                    field == 2 && wire == WIRE_LEN -> reader.readLengthDelimited { bytes ->
                        val inner = ProtoReader(bytes)
                        while (!inner.atEnd()) {
                            val (f, w) = inner.readTag()
                            if (f == 24 && w == WIRE_VARINT) treatWhitespaceAsSuffix = inner.readVarint() != 0L
                            else inner.skip(w)
                        }
                    }
                    else -> reader.skip(wire)
                }
            }
            require(pieceList.isNotEmpty()) { "SentencePiece model contains no pieces" }
            // Sanity-check the normalizer's precompiled charsmap header; the
            // unigram encoder trie is built from the pieces instead.
            val trieSize = if (charsmap.size >= 4) charsmap.u32(0) else 0
            require(trieSize in 1024 until charsmap.size - 4 && (trieSize and 0x3FF) == 0) {
                "SentencePiece model has no valid precompiled_charsmap"
            }
            return ParsedModel(
                pieces = pieceList,
                scores = scoreList.toFloatArray(),
                types = typeList.toIntArray(),
                charsmap = charsmap,
                addDummyPrefix = addDummyPrefix,
                removeExtraWhitespaces = removeExtraWhitespaces,
                escapeWhitespaces = escapeWhitespaces,
                treatWhitespaceAsSuffix = treatWhitespaceAsSuffix,
            )
        }
    }
}

/** Minimal protobuf wire-format reader for the fields this app consumes. */
internal class ProtoReader(private val data: ByteArray) {
    private var pos = 0

    fun atEnd(): Boolean = pos >= data.size

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(pos < data.size) { "Truncated protobuf varint" }
            val b = data[pos].toInt() and 0xFF
            pos++
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            require(shift < 64) { "Malformed protobuf varint" }
        }
    }

    fun readTag(): Pair<Int, Int> {
        val tag = readVarint()
        return (tag shr 3).toInt() to (tag and 7).toInt()
    }

    fun readFixed32(): Int {
        require(pos + 4 <= data.size) { "Truncated protobuf fixed32" }
        val v = data.u32(pos)
        pos += 4
        return v
    }

    /** Reads a length-delimited field and exposes its payload. */
    fun readLengthDelimited(consume: (ByteArray) -> Unit) {
        val bytes = readLengthDelimitedBytes()
        consume(bytes)
    }

    fun readLengthDelimitedBytes(): ByteArray {
        val length = readVarint().toInt()
        require(length >= 0 && pos + length <= data.size) { "Truncated protobuf payload" }
        val out = data.copyOfRange(pos, pos + length)
        pos += length
        return out
    }

    fun skip(wire: Int) {
        when (wire) {
            WIRE_VARINT -> readVarint()
            WIRE_FIXED64 -> { require(pos + 8 <= data.size); pos += 8 }
            WIRE_LEN -> readLengthDelimitedBytes()
            WIRE_FIXED32 -> readFixed32()
            else -> throw IllegalStateException("Unsupported protobuf wire type $wire")
        }
    }
}

internal const val WIRE_VARINT = 0
internal const val WIRE_FIXED64 = 1
internal const val WIRE_LEN = 2
internal const val WIRE_FIXED32 = 5
