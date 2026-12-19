package com.translatescreen.model

/*
 * Ported from Google SentencePiece (https://github.com/google/sentencepiece),
 * Apache License 2.0, Copyright 2017 Google Inc. See licenses/NOTICE.md and
 * licenses/sentencepiece-Apache-2.0.txt.
 */

/**
 * SentencePiece precompiled normalizer (nmt_nfkc) — a port of
 * `sentencepiece/src/normalizer.cc`.
 *
 * The blob layout is `<uint32 LE trie size><darts units><NUL-terminated
 * replacement strings>`; rules are applied longest-match-first over UTF-8
 * bytes, with dummy-prefix and whitespace handling exactly as the reference
 * implementation performs them.
 */
internal class SentencePieceNormalizer(
    precompiledCharsmap: ByteArray,
    private val addDummyPrefix: Boolean,
    private val removeExtraWhitespaces: Boolean,
    private val escapeWhitespaces: Boolean,
    private val treatWhitespaceAsSuffix: Boolean,
) {
    private val trie: DartsTrie
    private val strings: ByteArray

    init {
        require(precompiledCharsmap.size > 4) { "precompiled_charsmap is too small" }
        val trieSize = precompiledCharsmap.u32(0)
        require(trieSize >= 1024 && (trieSize and 0x3FF) == 0) { "precompiled_charsmap trie size is not a multiple of 1024" }
        require(trieSize < precompiledCharsmap.size - 4) { "precompiled_charsmap trie size exceeds the blob" }
        trie = DartsTrie(IntArray(trieSize / 4) { precompiledCharsmap.u32(4 + it * 4) })
        strings = precompiledCharsmap.copyOfRange(4 + trieSize, precompiledCharsmap.size)
        require(strings.isNotEmpty() && strings[strings.size - 1] == 0.toByte()) {
            "precompiled_charsmap string block must be NUL terminated"
        }
    }

    /** Normalizes a UTF-8 string exactly like `Normalizer::Normalize`. */
    fun normalize(input: String): String {
        val bytes = input.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return ""
        var rest = 0

        if (removeExtraWhitespaces) {
            while (rest < bytes.size) {
                val prefix = normalizePrefix(bytes, rest)
                if (!prefix.text.contentEquals(ASCII_SPACE_BYTES)) break
                rest += prefix.consumed
            }
            if (rest >= bytes.size) return ""
        }

        // kSpaceSymbol: U+2581 when escape_whitespaces (default), else ASCII.
        val symbol = if (escapeWhitespaces) SPACE_SYMBOL_BYTES else ASCII_SPACE_BYTES
        val out = java.io.ByteArrayOutputStream()
        fun addSpace() { out.write(symbol, 0, symbol.size) }
        if (!treatWhitespaceAsSuffix && addDummyPrefix) addSpace()

        var isPrevSpace = removeExtraWhitespaces
        while (rest < bytes.size) {
            val prefix = normalizePrefix(bytes, rest)
            val sp = prefix.text
            var start = 0
            if (isPrevSpace) {
                while (start < sp.size && sp[start] == ' '.code.toByte()) start++
            }
            if (start < sp.size) {
                for (n in start until sp.size) {
                    if (sp[n] == ' '.code.toByte()) addSpace() else out.write(sp[n].toInt() and 0xFF)
                }
                isPrevSpace = sp[sp.size - 1] == ' '.code.toByte()
            }
            rest += prefix.consumed
            if (!removeExtraWhitespaces) isPrevSpace = false
        }

        var raw = out.toByteArray()
        if (removeExtraWhitespaces) {
            var end = raw.size
            while (end >= symbol.size && raw.copyOfRange(end - symbol.size, end).contentEquals(symbol)) {
                end -= symbol.size
            }
            raw = raw.copyOf(end)
        }
        if (treatWhitespaceAsSuffix && addDummyPrefix) {
            val merged = ByteArray(raw.size + symbol.size)
            raw.copyInto(merged)
            symbol.copyInto(merged, raw.size)
            return String(merged, Charsets.UTF_8)
        }
        return String(raw, Charsets.UTF_8)
    }

    private class Prefix(val text: ByteArray, val consumed: Int)

    private fun normalizePrefix(input: ByteArray, from: Int): Prefix {
        if (from >= input.size) return Prefix(ByteArray(0), 0)
        var longestLength = 0
        var longestValue = 0
        val results = trie.commonPrefixSearch(input, from, input.size - from, MAX_TRIE_RESULTS)
        var k = 0
        while (k + 1 < results.size) {
            val value = results[k]
            val length = results[k + 1]
            if (longestLength == 0 || length > longestLength) {
                longestLength = length
                longestValue = value
            }
            k += 2
        }
        if (longestLength == 0 || longestLength > input.size - from || longestValue >= strings.size) {
            if (!isValidUtf8FirstSequence(input, from)) {
                return Prefix(REPLACEMENT_CHAR, 1)
            }
            val charLen = oneCharLen(input[from])
            return Prefix(input.copyOfRange(from, from + minOf(charLen, input.size - from)), minOf(charLen, input.size - from))
        }
        var end = longestValue
        while (end < strings.size && strings[end] != 0.toByte()) end++
        require(end < strings.size) { "precompiled_charsmap replacement is not NUL terminated" }
        return Prefix(strings.copyOfRange(longestValue, end), longestLength)
    }

    companion object {
        private const val MAX_TRIE_RESULTS = 32 // Normalizer::kMaxTrieResultsSize
        private val ASCII_SPACE_BYTES = byteArrayOf(' '.code.toByte())
        private val SPACE_SYMBOL_BYTES = byteArrayOf(0xE2.toByte(), 0x96.toByte(), 0x81.toByte()) // U+2581
        private val REPLACEMENT_CHAR = byteArrayOf(0xEF.toByte(), 0xBF.toByte(), 0xBD.toByte())

        /** First UTF-8 sequence length of the byte at `p` (`string_util::OneCharLen`). */
        fun oneCharLen(p: Byte): Int {
            val c = p.toInt() and 0xFF
            return when {
                c < 0x80 -> 1
                (c shr 5) == 0x6 -> 2
                (c shr 4) == 0xE -> 3
                (c shr 3) == 0xF -> 4
                else -> 1
            }
        }

        /**
         * Strictly validates the first UTF-8 sequence (RFC 3629: no overlong
         * encodings, no surrogates, no values above U+10FFFF).
         */
        fun isValidUtf8FirstSequence(input: ByteArray, from: Int): Boolean {
            val b0 = input[from].toInt() and 0xFF
            val len = when {
                b0 < 0x80 -> 1
                b0 in 0xC2..0xDF -> 2
                b0 in 0xE0..0xEF -> 3
                b0 in 0xF0..0xF4 -> 4
                else -> return false
            }
            if (from + len > input.size) return false
            var codePoint = b0 and (0x7F shr len)
            for (i in 1 until len) {
                val bi = input[from + i].toInt() and 0xFF
                if (bi and 0xC0 != 0x80) return false
                codePoint = (codePoint shl 6) or (bi and 0x3F)
            }
            return when (len) {
                1 -> true
                2 -> codePoint >= 0x80
                3 -> codePoint >= 0x800 && codePoint !in 0xD800..0xDFFF
                else -> codePoint >= 0x10000 && codePoint <= 0x10FFFF
            }
        }
    }
}

/** Little-endian uint32 read from a byte array. */
internal fun ByteArray.u32(offset: Int): Int {
    return (this[offset].toInt() and 0xFF) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        ((this[offset + 2].toInt() and 0xFF) shl 16) or
        ((this[offset + 3].toInt() and 0xFF) shl 24)
}
