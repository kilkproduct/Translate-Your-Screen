package com.translatescreen.model

/*
 * Trie construction follows Google SentencePiece (https://github.com/google/sentencepiece),
 * Apache License 2.0, Copyright 2017 Google Inc. See licenses/NOTICE.md and
 * licenses/sentencepiece-Apache-2.0.txt.
 */

/**
 * Byte trie over the SentencePiece vocabulary, built once at model load.
 *
 * SentencePiece does not serialize its unigram trie: `unigram_model.cc`
 * `Model::BuildTrie()` builds a darts-clone double array from the piece
 * strings at load time. This class performs the equivalent construction in a
 * compact open-addressed table (one `Long` per slot: packed `key + 1` in the
 * high half, child node in the low half) instead of porting the darts-clone
 * builder — the search contract exposed to `EncodeOptimized` is identical.
 *
 * A node is identified by its index; the child edge for `byte b` is keyed by
 * `(node shl 8) or b`. Leaf nodes store the vocabulary id of the piece that
 * ends there.
 */
internal class PieceTrie private constructor(
    private val slots: LongArray,
    private val leaves: IntArray,
) {
    private val mask = slots.size - 1

    /**
     * Walks the trie one byte at a time, mutating [walk] in place exactly like
     * the C++ `traverse(key, node_pos, key_pos, length)` out-parameters.
     * Processes bytes `[walk.keyPos, end)`; returns the vocabulary id of the
     * piece ending at the current node, -1 when the node is not a piece end,
     * or -2 on child mismatch.
     */
    fun traverse(key: ByteArray, walk: TrieWalk, end: Int): Int {
        var node = walk.nodePos
        while (walk.keyPos < end) {
            val edge = (node shl 8) or (key[walk.keyPos].toInt() and 0xFF)
            var index = slotFor(edge)
            var child = -1
            while (true) {
                val entry = slots[index]
                if (entry == 0L) break
                if ((entry ushr 32).toInt() - 1 == edge) {
                    child = (entry and 0xFFFFFFFFL).toInt()
                    break
                }
                index = (index + 1) and mask
            }
            if (child < 0) return -2
            node = child
            walk.nodePos = node
            walk.keyPos++
        }
        return if (node < leaves.size) leaves[node] else -1
    }

    private fun slotFor(edge: Int): Int {
        var hash = edge * 0x9E3779B9.toInt()
        hash = hash xor (hash ushr 15)
        return (hash ushr 1) and mask
    }

    companion object {
        /** Builds the trie for [pieces], where the list index is the vocabulary id. */
        fun build(pieces: List<String>): PieceTrie {
            val children = HashMap<Long, Int>(pieces.size * 4)
            var nodeCount = 1 // root = 0
            var leaves = IntArray(64) { -1 }
            fun ensureLeafCapacity(node: Int) {
                if (node >= leaves.size) {
                    val previous = leaves.size
                    // copyOf pads with 0, which would read as vocabulary id 0
                    // (<unk>); refill the extension with the -1 empty sentinel.
                    leaves = leaves.copyOf(maxOf(leaves.size * 2, node + 1))
                    for (i in previous until leaves.size) leaves[i] = -1
                }
            }
            for ((id, piece) in pieces.withIndex()) {
                if (piece.isEmpty()) continue
                var node = 0
                for (byte in piece.toByteArray(Charsets.UTF_8)) {
                    val edge = (node shl 8) or (byte.toInt() and 0xFF)
                    val existing = children[edge.toLong()]
                    node = if (existing != null) {
                        existing
                    } else {
                        val created = nodeCount++
                        children[edge.toLong()] = created
                        created
                    }
                    ensureLeafCapacity(node)
                }
                ensureLeafCapacity(node)
                // Duplicate piece strings keep the first id, matching
                // `pieceToId.putIfAbsent` semantics in the model loader.
                if (leaves[node] == -1) leaves[node] = id
            }
            require(nodeCount < (1 shl 23)) { "SentencePiece trie has too many nodes" }

            var capacity = 16
            while (capacity < children.size * 2) capacity = capacity shl 1
            val slots = LongArray(capacity)
            val mask = capacity - 1
            for ((edgeKey, child) in children) {
                val edge = edgeKey.toInt()
                var hash = edge * 0x9E3779B9.toInt()
                hash = hash xor (hash ushr 15)
                var index = (hash ushr 1) and mask
                while (slots[index] != 0L) index = (index + 1) and mask
                slots[index] = ((edge + 1).toLong() shl 32) or (child.toLong() and 0xFFFFFFFFL)
            }
            return PieceTrie(slots, leaves.copyOf(nodeCount))
        }
    }
}
