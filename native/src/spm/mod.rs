//! SentencePiece UNIGRAM model loader + encoder. Port of the previous Kotlin
//! `SentencePieceModel`, following Google SentencePiece (Apache-2.0,
//! see licenses/NOTICE.md): parses the needed `ModelProto` subset from the
//! protobuf wire format, then runs the reference normalizer and the
//! `EncodeOptimized` Viterbi path from `sentencepiece/src/unigram_model.cc`.
//!
//! Returned ids are SentencePiece piece ids; mapping to the Marian
//! vocabulary happens in `crate::tokenizer::MarianTokenizer` via vocab.json.

pub mod normalizer;
pub mod proto;
pub mod trie;

use normalizer::SentencePieceNormalizer;
use proto::{ProtoReader, WIRE_FIXED32, WIRE_LEN, WIRE_VARINT};
use trie::{PieceTrie, TrieWalk};

// ModelProto.SentencePiece.Type: NORMAL=1 UNKNOWN=2 CONTROL=3 UNUSED=4 USER_DEFINED=5
const TYPE_NORMAL: i32 = 1;
const TYPE_USER_DEFINED: i32 = 5;
const TYPE_UNUSED: i32 = 4;
const UNK_PENALTY: f32 = 10.0;
const SCORE_RESET: f32 = 100000.0;

pub struct SentencePieceModel {
    pub pieces: Vec<String>,
    scores: Vec<f32>,
    types: Vec<i32>,
    piece_to_id: std::collections::HashMap<String, usize>,
    unk_id: usize,
    min_score: f32,
    normalizer: SentencePieceNormalizer,
    trie: PieceTrie,
}

struct ParsedModel {
    pieces: Vec<String>,
    scores: Vec<f32>,
    types: Vec<i32>,
    charsmap: Vec<u8>,
    add_dummy_prefix: bool,
    remove_extra_whitespaces: bool,
    escape_whitespaces: bool,
    treat_whitespace_as_suffix: bool,
}

impl SentencePieceModel {
    pub fn new(model_bytes: &[u8]) -> Result<Self, String> {
        let parsed = parse_model_proto(model_bytes)?;
        if parsed.pieces.len() <= 1 {
            return Err("SentencePiece model has no pieces".into());
        }
        if parsed.pieces.iter().any(|p| p.is_empty()) {
            return Err("SentencePiece model contains an empty piece".into());
        }
        let mut piece_to_id = std::collections::HashMap::with_capacity(parsed.pieces.len() * 2);
        for (index, piece) in parsed.pieces.iter().enumerate() {
            piece_to_id.entry(piece.clone()).or_insert(index);
        }
        let unk_id = parsed
            .pieces
            .iter()
            .position(|p| p == "<unk>")
            .unwrap_or(0);
        let mut min = f32::MAX;
        for i in 0..parsed.scores.len() {
            let score = parsed.scores[i];
            if score.is_nan() || score.is_infinite() {
                return Err("SentencePiece score is NaN or Inf".into());
            }
            if parsed.types[i] == TYPE_NORMAL && score < min {
                min = score;
            }
        }
        if min == f32::MAX {
            return Err("SentencePiece model has no normal pieces".into());
        }
        let normalizer = SentencePieceNormalizer::new(
            &parsed.charsmap,
            parsed.add_dummy_prefix,
            parsed.remove_extra_whitespaces,
            parsed.escape_whitespaces,
            parsed.treat_whitespace_as_suffix,
        )?;
        // The unigram trie is not part of the model file: sentencepiece
        // builds it from the piece strings at load (unigram_model.cc BuildTrie).
        let trie = PieceTrie::build(&parsed.pieces)?;
        Ok(Self {
            pieces: parsed.pieces,
            scores: parsed.scores,
            types: parsed.types,
            piece_to_id,
            unk_id,
            min_score: min,
            normalizer,
            trie,
        })
    }

    /// Normalizes `text` the way the reference `SentencePieceProcessor` does.
    pub fn normalize(&self, text: &str) -> Result<String, String> {
        self.normalizer.normalize(text)
    }

    /// Encodes normalized text into SentencePiece piece ids (`EncodeOptimized`).
    pub fn encode_normalized(&self, normalized: &str) -> Result<Vec<i32>, String> {
        let bytes = normalized.as_bytes();
        let size = bytes.len();
        if size == 0 {
            return Ok(Vec::new());
        }

        let mut best_score = vec![0f32; size + 1];
        let mut best_start = vec![usize::MAX; size + 1]; // -1 sentinel
        let mut best_id = vec![-1i32; size + 1];
        let unk_score = self.min_score - UNK_PENALTY;

        let mut starts_at = 0usize;
        let mut max_frontier = 0usize;
        while starts_at < size {
            let mut walk = TrieWalk { node_pos: 0, key_pos: starts_at };
            let mut score_till_here = best_score[starts_at];
            if score_till_here < -SCORE_RESET || score_till_here > SCORE_RESET {
                let offset = score_till_here;
                let mut i = starts_at;
                while i <= max_frontier {
                    if i == starts_at || best_start[i] != usize::MAX {
                        best_score[i] -= offset;
                    }
                    i += 1;
                }
                score_till_here = 0.0;
            }
            let mut has_single_node = false;
            let mblen = normalizer::one_char_len(bytes[starts_at]).min(size - starts_at);
            while walk.key_pos < size {
                let next_pos = walk.key_pos + 1;
                let ret = self.trie.traverse(bytes, &mut walk, next_pos);
                if ret == -2 {
                    break;
                }
                if ret >= 0 && (ret as usize) < self.pieces.len() {
                    if self.types[ret as usize] == TYPE_UNUSED {
                        continue;
                    }
                    if walk.key_pos > max_frontier {
                        max_frontier = walk.key_pos;
                    }
                    let length = walk.key_pos - starts_at;
                    let piece_score = if self.types[ret as usize] == TYPE_USER_DEFINED {
                        0.1 * (length as f32 - 1.0)
                    } else {
                        self.scores[ret as usize]
                    };
                    let candidate = piece_score + score_till_here;
                    if best_start[walk.key_pos] == usize::MAX || candidate > best_score[walk.key_pos] {
                        best_score[walk.key_pos] = candidate;
                        best_start[walk.key_pos] = starts_at;
                        best_id[walk.key_pos] = ret;
                    }
                    if !has_single_node && length == mblen {
                        has_single_node = true;
                    }
                }
            }
            if !has_single_node {
                if starts_at + mblen > max_frontier {
                    max_frontier = starts_at + mblen;
                }
                let candidate = unk_score + score_till_here;
                let at = starts_at + mblen;
                if best_start[at] == usize::MAX || candidate > best_score[at] {
                    best_score[at] = candidate;
                    best_start[at] = starts_at;
                    best_id[at] = self.unk_id as i32;
                }
            }
            starts_at += mblen;
        }

        let mut ids: Vec<i32> = Vec::with_capacity(size);
        let mut ends_at = size;
        while ends_at > 0 {
            let start = best_start[ends_at];
            if start == usize::MAX || start >= ends_at {
                return Err("SentencePiece lattice has no path to the start".into());
            }
            ids.push(best_id[ends_at]);
            ends_at = start;
        }
        ids.reverse();
        Ok(ids)
    }

    /// Convenience: normalize + encode in one step.
    pub fn encode(&self, text: &str) -> Result<Vec<i32>, String> {
        let normalized = self.normalize(text)?;
        self.encode_normalized(&normalized)
    }

    pub fn piece(&self, id: i32) -> Result<&str, String> {
        self.pieces
            .get(id as usize)
            .map(|s| s.as_str())
            .ok_or_else(|| format!("SentencePiece id {id} out of range"))
    }
}

fn parse_model_proto(data: &[u8]) -> Result<ParsedModel, String> {
    let mut pieces: Vec<String> = Vec::with_capacity(32768);
    let mut score_list: Vec<f32> = Vec::with_capacity(32768);
    let mut type_list: Vec<i32> = Vec::with_capacity(32768);
    let mut charsmap: Vec<u8> = Vec::new();
    let mut add_dummy_prefix = true;
    let mut remove_extra_whitespaces = true;
    let mut escape_whitespaces = true;
    let mut treat_whitespace_as_suffix = false;

    let mut reader = ProtoReader::new(data);
    while !reader.at_end() {
        let (field, wire) = reader.read_tag()?;
        match (field, wire) {
            (1, WIRE_LEN) => {
                let bytes = reader.read_length_delimited()?;
                let mut piece = String::new();
                let mut score = 0f32;
                let mut type_ = 1i32;
                let mut inner = ProtoReader::new(bytes);
                while !inner.at_end() {
                    let (f, w) = inner.read_tag()?;
                    match (f, w) {
                        (1, WIRE_LEN) => {
                            piece.push_str(&String::from_utf8_lossy(inner.read_length_delimited()?));
                        }
                        (2, WIRE_FIXED32) => score = f32::from_bits(inner.read_fixed32()?),
                        (3, WIRE_VARINT) => type_ = inner.read_varint()? as i32,
                        _ => inner.skip(w)?,
                    }
                }
                pieces.push(piece);
                score_list.push(score);
                type_list.push(type_);
            }
            (3, WIRE_LEN) => {
                // NormalizerSpec: 1=name, 2=precompiled_charsmap,
                // 3/4/5=add_dummy_prefix / remove_extra_whitespaces /
                // escape_whitespaces (bools, default true).
                let bytes = reader.read_length_delimited()?;
                let mut inner = ProtoReader::new(bytes);
                while !inner.at_end() {
                    let (f, w) = inner.read_tag()?;
                    match (f, w) {
                        (2, WIRE_LEN) => charsmap = inner.read_length_delimited()?.to_vec(),
                        (3, WIRE_VARINT) => add_dummy_prefix = inner.read_varint()? != 0,
                        (4, WIRE_VARINT) => remove_extra_whitespaces = inner.read_varint()? != 0,
                        (5, WIRE_VARINT) => escape_whitespaces = inner.read_varint()? != 0,
                        _ => inner.skip(w)?,
                    }
                }
            }
            (2, WIRE_LEN) => {
                let bytes = reader.read_length_delimited()?;
                let mut inner = ProtoReader::new(bytes);
                while !inner.at_end() {
                    let (f, w) = inner.read_tag()?;
                    if f == 24 && w == WIRE_VARINT {
                        treat_whitespace_as_suffix = inner.read_varint()? != 0;
                    } else {
                        inner.skip(w)?;
                    }
                }
            }
            _ => reader.skip(wire)?,
        }
    }
    if pieces.is_empty() {
        return Err("SentencePiece model contains no pieces".into());
    }
    // Sanity-check the normalizer's precompiled charsmap header; the unigram
    // encoder trie is built from the pieces instead.
    let trie_size = if charsmap.len() >= 4 {
        proto::u32_at(&charsmap, 0) as usize
    } else {
        0
    };
    let charsmap_bound = charsmap.len().saturating_sub(4);
    if trie_size < 1024 || trie_size >= charsmap_bound || trie_size & 0x3FF != 0 {
        return Err("SentencePiece model has no valid precompiled_charsmap".into());
    }
    Ok(ParsedModel {
        pieces,
        scores: score_list,
        types: type_list,
        charsmap,
        add_dummy_prefix,
        remove_extra_whitespaces,
        escape_whitespaces,
        treat_whitespace_as_suffix,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn one_char_len_matches_string_util() {
        assert_eq!(normalizer::one_char_len(b'a'), 1);
        assert_eq!(normalizer::one_char_len(0xC3), 2);
        assert_eq!(normalizer::one_char_len(0xE4), 3);
        assert_eq!(normalizer::one_char_len(0xF0), 4);
        assert_eq!(normalizer::one_char_len(0xFF), 4); // table[15] = 4
    }

    #[test]
    fn utf8_first_sequence_rejects_overlong_and_surrogates() {
        assert!(normalizer::is_valid_utf8_first_sequence(b"a", 0));
        assert!(normalizer::is_valid_utf8_first_sequence(&[0xC3, 0xA9], 0));
        // Overlong encoding of '/'.
        assert!(!normalizer::is_valid_utf8_first_sequence(&[0xC0, 0xAF], 0));
        // CESU-8 surrogate half.
        assert!(!normalizer::is_valid_utf8_first_sequence(&[0xED, 0xA0, 0x80], 0));
        // Truncated sequence.
        assert!(!normalizer::is_valid_utf8_first_sequence(&[0xE4, 0xB8], 0));
    }

    #[test]
    fn proto_reader_reads_varint_and_length_delimited() {
        // field 1, wire 2, length 3, payload "abc" => 0x0A 0x03 'a' 'b' 'c'
        let data = [0x0A, 0x03, b'a', b'b', b'c'];
        let mut reader = ProtoReader::new(&data);
        let (field, wire) = reader.read_tag().unwrap();
        assert_eq!((field, wire), (1, WIRE_LEN));
        assert_eq!(reader.read_length_delimited().unwrap(), b"abc");
        assert!(reader.at_end());
    }

    #[test]
    fn proto_reader_rejects_truncated_varint() {
        let data = [0x80u8]; // continuation bit with no terminator
        let mut reader = ProtoReader::new(&data);
        assert!(reader.read_varint().is_err());
    }
}
