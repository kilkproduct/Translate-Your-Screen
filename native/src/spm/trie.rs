//! Byte tries used by the SentencePiece encoder and the precompiled
//! normalizer. Ports of the previous Kotlin `PieceTrie` and `DartsTrie`,
//! themselves derived from Google SentencePiece (Apache-2.0,
//! see licenses/NOTICE.md): the unigram encoder trie built at load
//! (`unigram_model.cc BuildTrie`) and the darts-clone double array from
//! `third_party/darts_clone/darts.h` used over `precompiled_charsmap`.

/// Mutable (node_pos, key_pos) pair threaded through the traverse calls,
/// mirroring the C++ out-parameters.
#[derive(Default)]
pub struct TrieWalk {
    pub node_pos: usize,
    pub key_pos: usize,
}

#[inline]
fn edge_hash_index(edge: u32, mask: usize) -> usize {
    let mut hash = edge.wrapping_mul(0x9E37_79B9);
    hash ^= hash >> 15;
    ((hash >> 1) as usize) & mask
}

/// Open-addressed byte trie over the vocabulary. One `u64` per slot: packed
/// `key + 1` in the high half, child node in the low half; leaves store the
/// vocabulary id of the piece ending at a node (-1 = not a piece end).
pub struct PieceTrie {
    slots: Vec<u64>,
    leaves: Vec<i32>,
    mask: usize,
}

impl PieceTrie {
    /// Builds the trie for `pieces`, where the list index is the vocabulary id.
    pub fn build(pieces: &[String]) -> Result<Self, String> {
        let mut children: std::collections::HashMap<u32, usize> =
            std::collections::HashMap::with_capacity(pieces.len() * 4);
        let mut node_count: usize = 1; // root = 0
        let mut leaves: Vec<i32> = vec![-1; 64];
        for (id, piece) in pieces.iter().enumerate() {
            if piece.is_empty() {
                continue;
            }
            let mut node: usize = 0;
            for byte in piece.as_bytes() {
                let edge = ((node as u32) << 8) | (*byte as u32);
                node = if let Some(existing) = children.get(&edge) {
                    *existing
                } else {
                    let created = node_count;
                    node_count += 1;
                    children.insert(edge, created);
                    created
                };
                ensure_leaf_capacity(&mut leaves, node);
            }
            ensure_leaf_capacity(&mut leaves, node);
            // Duplicate piece strings keep the first id, matching the
            // putIfAbsent semantics of the model loader.
            if leaves[node] == -1 {
                leaves[node] = id as i32;
            }
        }
        if node_count >= (1 << 23) {
            return Err("SentencePiece trie has too many nodes".into());
        }

        let mut capacity = 16usize;
        while capacity < children.len() * 2 {
            capacity <<= 1;
        }
        let mut slots = vec![0u64; capacity];
        let mask = capacity - 1;
        for (edge, child) in &children {
            let mut index = edge_hash_index(*edge, mask);
            while slots[index] != 0 {
                index = (index + 1) & mask;
            }
            slots[index] = ((*edge as u64 + 1) << 32) | (*child as u64 & 0xFFFF_FFFF);
        }
        leaves.truncate(node_count);
        Ok(Self {
            slots,
            leaves,
            mask,
        })
    }

    /// Walks the trie one byte at a time, mutating `walk` in place exactly
    /// like the C++ `traverse(key, node_pos, key_pos, length)` out-parameters.
    /// Processes bytes `[walk.key_pos, end)`; returns the vocabulary id of
    /// the piece ending at the current node, -1 when the node is not a piece
    /// end, or -2 on child mismatch.
    pub fn traverse(&self, key: &[u8], walk: &mut TrieWalk, end: usize) -> i32 {
        let mut node = walk.node_pos;
        while walk.key_pos < end {
            let edge = ((node as u32) << 8) | (key[walk.key_pos] as u32);
            let mut index = edge_hash_index(edge, self.mask);
            let mut child: Option<usize> = None;
            loop {
                let entry = self.slots[index];
                if entry == 0 {
                    break;
                }
                if ((entry >> 32) as u32).wrapping_sub(1) == edge {
                    child = Some((entry & 0xFFFF_FFFF) as usize);
                    break;
                }
                index = (index + 1) & self.mask;
            }
            let child = match child {
                Some(c) => c,
                None => return -2,
            };
            node = child;
            walk.node_pos = node;
            walk.key_pos += 1;
        }
        if node < self.leaves.len() {
            self.leaves[node]
        } else {
            -1
        }
    }
}

fn ensure_leaf_capacity(leaves: &mut Vec<i32>, node: usize) {
    if node >= leaves.len() {
        let target = (leaves.len() * 2).max(node + 1);
        // Resize pads with 0, which would read as vocabulary id 0 (<unk>);
        // fill the extension with the -1 empty sentinel.
        leaves.resize(target, -1);
    }
}

/// Darts-clone double-array trie over raw bytes (`darts.h` commonPrefixSearch
/// and traverse). Units keep their serialized 32-bit bit patterns:
/// bit 8 leaf flag, bits 0..7 + bit 31 label, bits 10..31 shifted by bit 9
/// (wide-offset encoding).
pub struct DartsTrie {
    array: Vec<i32>,
}

#[inline]
fn has_leaf(unit: i32) -> bool {
    ((unit as u32) >> 8) & 1 == 1
}
#[inline]
fn leaf_value(unit: i32) -> i32 {
    unit & 0x7FFF_FFFF
}
#[inline]
fn label(unit: i32) -> i32 {
    unit & 0x8000_00FFu32 as i32
}
#[inline]
fn offset(unit: i32) -> i32 {
    let shifted = (unit as u32) >> 10;
    if unit & 0x200 != 0 {
        (shifted << 8) as i32
    } else {
        shifted as i32
    }
}

impl DartsTrie {
    pub fn new(array: Vec<i32>) -> Self {
        Self { array }
    }

    fn at(&self, index: i32) -> Result<i32, String> {
        if index < 0 || index as usize >= self.array.len() {
            return Err(format!(
                "SentencePiece trie index {index} outside {} units",
                self.array.len()
            ));
        }
        Ok(self.array[index as usize])
    }

    /// Finds every key prefix present in the trie. Returns flat
    /// `[value, matchedByteLength]` pairs, capped at `max_results` entries
    /// to mirror the C++ `result_pair_type` buffer contract.
    pub fn common_prefix_search(
        &self,
        key: &[u8],
        from: usize,
        length: usize,
        max_results: usize,
    ) -> Result<Vec<i32>, String> {
        let mut results: Vec<i32> = vec![0; max_results * 2];
        let mut stored = 0usize;
        let mut node_pos: i32 = 0;
        let mut unit = self.at(node_pos)?;
        node_pos ^= offset(unit);
        let mut i = 0usize;
        while i < length {
            let k = key[from + i] as i32;
            node_pos ^= k;
            unit = self.at(node_pos)?;
            if label(unit) != k {
                break;
            }
            node_pos ^= offset(unit);
            if has_leaf(unit) && stored < max_results {
                results[stored * 2] = leaf_value(self.at(node_pos)?);
                results[stored * 2 + 1] = (i + 1) as i32;
                stored += 1;
            }
            i += 1;
        }
        results.truncate(stored * 2);
        Ok(results)
    }

    /// Walks the trie one byte at a time, mutating `walk` in place like the
    /// C++ `traverse`. Returns the matched value, -1 when the current node
    /// has no leaf, or -2 on label mismatch.
    pub fn traverse(&self, key: &[u8], walk: &mut TrieWalk, end: usize) -> Result<i32, String> {
        let mut id: i32 = walk.node_pos as i32;
        let mut unit = self.at(id)?;
        while walk.key_pos < end {
            let k = key[walk.key_pos] as i32;
            id = id ^ offset(unit) ^ k;
            unit = self.at(id)?;
            if label(unit) != k {
                return Ok(-2);
            }
            walk.node_pos = id as usize;
            walk.key_pos += 1;
        }
        if !has_leaf(unit) {
            return Ok(-1);
        }
        Ok(leaf_value(self.at(id ^ offset(unit))?))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn piece_trie_finds_pieces_and_reports_mismatch() {
        let pieces: Vec<String> = ["<unk>", "ab", "abc", "b"]
            .iter()
            .map(|s| s.to_string())
            .collect();
        let trie = PieceTrie::build(&pieces).unwrap();
        let mut walk = TrieWalk::default();
        // "abc" matches piece id 2 end-to-end.
        assert_eq!(trie.traverse(b"abc", &mut walk, 3), 2);
        // Walking only "ab" ends at piece id 1.
        let mut walk = TrieWalk::default();
        assert_eq!(trie.traverse(b"ab", &mut walk, 2), 1);
        // A byte with no outgoing edge reports the C++ -2 mismatch.
        let mut walk = TrieWalk::default();
        assert_eq!(trie.traverse(b"ax", &mut walk, 2), -2);
    }

    #[test]
    fn duplicate_piece_keeps_first_id() {
        let pieces: Vec<String> = ["x", "dup", "dup"].iter().map(|s| s.to_string()).collect();
        let trie = PieceTrie::build(&pieces).unwrap();
        let mut walk = TrieWalk::default();
        assert_eq!(trie.traverse(b"dup", &mut walk, 3), 1);
    }

    #[test]
    fn darts_bit_helpers_follow_serialized_unit_layout() {
        let leaf_unit: i32 = (1 << 8) | 7; // parent unit with the leaf flag
        assert!(has_leaf(leaf_unit));
        // darts-clone value(): `unit & ((1 << 31) - 1)` — the flag lives on
        // the parent; value units are read from the derived position and are
        // kept verbatim (only the sign bit is cleared).
        assert_eq!(leaf_value(leaf_unit), leaf_unit);
        assert_eq!(leaf_value(-2), 0x7FFF_FFFE);
        // Label keeps bits 0..7 and bit 31, masks bit 8 (the leaf flag).
        let labelled: i32 = 0x8000_0000u32 as i32 | b'a' as i32;
        assert_eq!(label(labelled), labelled);
        // Wide-offset form: bit 9 set multiplies the offset by 256.
        let wide: i32 = (3 << 10) | 0x200;
        assert_eq!(offset(wide), 3 << 8);
        let narrow: i32 = 5 << 10;
        assert_eq!(offset(narrow), 5);
    }
}
