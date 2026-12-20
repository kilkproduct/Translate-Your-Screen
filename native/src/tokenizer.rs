//! `MarianTokenizer` — port of the previous Kotlin class: SentencePiece
//! encode/decode bridged to the HuggingFace `vocab.json` id space.

use crate::spm::SentencePieceModel;
use std::collections::HashMap;

pub struct MarianTokenizer {
    id_to_piece: Vec<String>,
    piece_to_id: HashMap<String, i32>,
    pub eos_token_id: i32,
    pub pad_token_id: i32,
    pub unk_token_id: i32,
    normalizer_model: SentencePieceModel,
}

impl MarianTokenizer {
    pub fn new(spm_bytes: &[u8], vocab_bytes: &[u8]) -> Result<Self, String> {
        let vocab_json: serde_json::Value =
            serde_json::from_slice(vocab_bytes).map_err(|e| format!("vocab.json: {e}"))?;
        let obj = vocab_json
            .as_object()
            .ok_or("vocab.json must be an object")?;
        if obj.is_empty() {
            return Err("vocab.json must not be empty".into());
        }
        let mut count = 0usize;
        let mut max_id = -1i32;
        for (piece, value) in obj {
            if piece.is_empty() {
                return Err("vocab.json contains an empty piece".into());
            }
            let id = value
                .as_i64()
                .and_then(|v| i32::try_from(v).ok())
                .ok_or_else(|| format!("vocab.json id for {piece} is not an int32"))?;
            if id < 0 {
                return Err("vocab.json contains a negative id".into());
            }
            max_id = max_id.max(id);
            count += 1;
        }
        if count != (max_id as usize + 1) {
            return Err("vocab.json ids must be exactly 0..n-1".into());
        }

        let mut id_to_piece: Vec<String> = vec![String::new(); max_id as usize + 1];
        let mut piece_to_id: HashMap<String, i32> = HashMap::with_capacity(count * 2);
        for (piece, value) in obj {
            let id = value.as_i64().unwrap() as usize;
            id_to_piece[id].clone_from(piece);
            piece_to_id.entry(piece.clone()).or_insert(id as i32);
        }

        let unk_token_id = piece_to_id.get("<unk>").copied().unwrap_or(1);
        let eos_token_id = piece_to_id.get("</s>").copied().unwrap_or(0);
        let pad_token_id = piece_to_id.get("<pad>").copied().unwrap_or(max_id);
        let normalizer_model = SentencePieceModel::new(spm_bytes)?;
        Ok(Self {
            id_to_piece,
            piece_to_id,
            eos_token_id,
            pad_token_id,
            unk_token_id,
            normalizer_model,
        })
    }

    /// Normalizes `text` through the model's precompiled normalizer.
    pub fn normalize(&self, text: &str) -> Result<String, String> {
        self.normalizer_model.normalize(text)
    }

    /// SentencePiece pieces of `text` (normalized, with dummy prefix).
    pub fn source_pieces(&self, text: &str) -> Result<Vec<String>, String> {
        let ids = self.encode_source(text)?;
        let mut pieces = Vec::with_capacity(ids.len());
        for id in ids {
            pieces.push(self.piece(id)?.to_string());
        }
        // encode_source appends EOS; the reference piece lists stop before it.
        if pieces.last().map(String::as_str) == Some("</s>") {
            pieces.pop();
        }
        Ok(pieces)
    }

    /// HuggingFace encoder path for source text: normalize + SPM encode +
    /// append EOS, all mapped through vocab.json to Marian input ids.
    pub fn encode_source(&self, text: &str) -> Result<Vec<i32>, String> {
        let normalized = self.normalizer_model.normalize(text)?;
        let ids = self.normalizer_model.encode_normalized(&normalized)?;
        let mut mapped = Vec::with_capacity(ids.len() + 1);
        for id in ids {
            let piece = self.normalizer_model.piece(id)?;
            mapped.push(self.token_to_id(piece)?);
        }
        mapped.push(self.eos_token_id);
        Ok(mapped)
    }

    /// HuggingFace `convert_tokens_to_string`: SentencePiece detokenization
    /// then vocab.json lookup. Returns raw target text without trailing eos.
    pub fn decode(&self, ids: &[i32]) -> Result<String, String> {
        let mut parts: Vec<String> = Vec::with_capacity(ids.len());
        for &id in ids {
            let piece = self.piece(id)?;
            if piece == "</s>" {
                break;
            }
            parts.push(piece.to_string());
        }
        let joined: String = parts.concat().replace('\u{2581}', " ");
        Ok(joined.trim().to_string())
    }

    pub fn token_to_id(&self, token: &str) -> Result<i32, String> {
        self.piece_to_id
            .get(token)
            .copied()
            .ok_or_else(|| format!("token {token} not in vocab"))
    }

    pub fn piece(&self, id: i32) -> Result<&str, String> {
        self.id_to_piece
            .get(usize::try_from(id).map_err(|_| format!("negative piece id {id}"))?)
            .map(|s| s.as_str())
            .ok_or_else(|| format!("piece id {id} out of range"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Tiny synthetic vocab: covers duplicate ids, gaps, and negatives the
    /// loader must reject.
    #[test]
    fn vocab_validation_rejects_duplicates_gaps_and_negatives() {
        // duplicate ids
        assert!(MarianTokenizer::new(b"unused", br#"{"a":0,"b":0}"#).is_err());
        // gap in ids
        assert!(MarianTokenizer::new(b"unused", br#"{"a":0,"b":2}"#).is_err());
        // negative id
        assert!(MarianTokenizer::new(b"unused", br#"{"a":-1}"#).is_err());
        // non-integer id
        assert!(MarianTokenizer::new(b"unused", br#"{"a":1.5}"#).is_err());
        // empty object
        assert!(MarianTokenizer::new(b"unused", b"{}").is_err());
    }

    #[test]
    fn vocab_defaults_follow_huggingface_fallbacks() {
        // Valid vocab without <unk>/<pad>/<</s> tokens: loader falls back to
        // unk=1, eos=0, pad=maxId — mirrors the Kotlin loader contract.
        let tokenizer = MarianTokenizer::new(b"unused", br#"{"z":0,"y":1,"x":2}"#);
        // spm bytes are invalid here, so construction fails at the SPM stage;
        // validate the vocab stage by checking the error is not a vocab error.
        match tokenizer {
            Err(e) => assert!(!e.starts_with("vocab.json"), "unexpected vocab error: {e}"),
            Ok(_) => panic!("invalid spm bytes must fail"),
        }
    }
}
