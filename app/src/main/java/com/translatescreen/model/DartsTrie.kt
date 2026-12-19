package com.translatescreen.model

/*
 * Ported from Google SentencePiece (https://github.com/google/sentencepiece),
 * Apache License 2.0, Copyright 2017 Google Inc. See licenses/NOTICE.md and
 * licenses/sentencepiece-Apache-2.0.txt.
 */

/**
 * Darts-clone double-array trie over raw bytes.
 *
 * This is a direct port of the search routines from sentencepiece's vendored
 * `third_party/darts_clone/darts.h` (`commonPrefixSearch` and `traverse`),
 * used by the normalizer over the model's `precompiled_charsmap` trie. (The
 * unigram encoder trie is not serialized — see [PieceTrie].) Units keep their
 * serialized 32-bit bit patterns:
 *
 *  - bit 8: leaf flag
 *  - bits 0..7 + bit 31: label
 *  - bits 10..31 shifted by bit 9 (wide-offset encoding): child offset
 */
internal class DartsTrie(units: IntArray) {
    private val array = units

    /**
     * Finds every key prefix present in the trie. Returns a flat array of
     * `[value, matchedByteLength]` pairs, capped at [maxResults] entries to
     * mirror the C++ `result_pair_type` buffer contract (the caller also caps
     * the reported count, so truncation is behavior-preserving).
     */
    fun commonPrefixSearch(key: ByteArray, from: Int, length: Int, maxResults: Int): IntArray {
        val results = IntArray(maxResults * 2)
        var stored = 0
        var nodePos = 0
        var unit = at(nodePos)
        nodePos = nodePos xor unit.offset()
        var i = 0
        while (i < length) {
            val k = key[from + i].toInt() and 0xFF
            nodePos = nodePos xor k
            unit = at(nodePos)
            if (unit.label() != k) break
            nodePos = nodePos xor unit.offset()
            if (unit.hasLeaf() && stored < maxResults) {
                results[stored * 2] = at(nodePos).leafValue()
                results[stored * 2 + 1] = i + 1
                stored++
            }
            i++
        }
        return if (stored == results.size) results else results.copyOf(stored * 2)
    }

    /**
     * Walks the trie one byte at a time, mutating [walk] in place exactly like
     * the C++ `traverse(key, node_pos, key_pos, length)` out-parameters.
     * Processes bytes `[walk.keyPos, end)`; returns the matched value, -1 when
     * the current node has no leaf, or -2 on label mismatch.
     */
    fun traverse(key: ByteArray, walk: TrieWalk, end: Int): Int {
        var id = walk.nodePos
        var unit = at(id)
        while (walk.keyPos < end) {
            val k = key[walk.keyPos].toInt() and 0xFF
            id = id xor unit.offset() xor k
            unit = at(id)
            if (unit.label() != k) return -2
            walk.nodePos = id
            walk.keyPos++
        }
        if (!unit.hasLeaf()) return -1
        return at(id xor unit.offset()).leafValue()
    }

    private fun at(index: Int): Int {
        if (index < 0 || index >= array.size) {
            throw IllegalStateException("SentencePiece trie index $index outside ${array.size} units")
        }
        return array[index]
    }
}

/** Mutable (nodePos, keyPos) pair threaded through [DartsTrie.traverse]. */
internal class TrieWalk(var nodePos: Int = 0, var keyPos: Int = 0)

private fun Int.hasLeaf(): Boolean = ((this ushr 8) and 1) == 1
private fun Int.leafValue(): Int = this and 0x7FFFFFFF
private fun Int.label(): Int = this and 0x800000FF.toInt()
private fun Int.offset(): Int = (this ushr 10) shl (if ((this and 0x200) != 0) 8 else 0)
