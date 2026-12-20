//! Legacy causal-wordpiece ONNX pack support — port of the previous Kotlin
//! `OfflineTranslator` legacy path (`loadLegacy` + `LoadedModel`): vocab
//! validation, WordPiece tokenize, greedy argmax decoding, and detokenize.
//!
//! The NNAPI attempt from the Kotlin path is intentionally dropped: CPU is
//! the supported backend for this pack format (the Marian path is CPU-only
//! as well), and the telemetry backend string says so.

use crate::config::{legacy_pack_meta, LegacyPackMeta};
use ndarray::{ArrayD, CowArray, IxDyn};
use ort::environment::Environment;
use ort::GraphOptimizationLevel;
use ort::{Session, SessionBuilder};
use ort::value::Value;
use std::collections::HashMap;
use std::path::Path;
use unicode_general_category::{get_general_category, GeneralCategory};
use unicode_normalization::UnicodeNormalization;

pub const LEGACY_BACKEND: &str = "ONNX Runtime CPU";

pub struct LegacyEngine {
    meta: LegacyPackMeta,
    token_ids: HashMap<String, i32>,
    vocabulary: Vec<String>,
    direction_id: i32,
    session: Session,
}

fn open_model(env: &std::sync::Arc<Environment>, path: &Path) -> Result<Session, String> {
    SessionBuilder::new(env)
        .map_err(|e| format!("session builder: {e}"))?
        .with_optimization_level(GraphOptimizationLevel::Level3)
        .map_err(|e| format!("optimization level: {e}"))?
        .with_intra_threads(2)
        .map_err(|e| format!("intra-op threads: {e}"))?
        .with_model_from_file(path)
        .map_err(|e| format!("load {}: {e}", path.display()))
}

impl LegacyEngine {
    pub fn new(pack_dir: &Path) -> Result<Self, String> {
        let meta = legacy_pack_meta(pack_dir)?;
        if !(1..=256).contains(&meta.max_new_tokens) {
            return Err("Invalid token limits".into());
        }
        if meta.bos_token_id < 0
            || meta.eos_token_id < 0
            || meta.unknown_token_id < 0
            || meta.direction_token.trim().is_empty()
            || meta.input_ids_name.is_empty()
            || meta.attention_mask_name.is_empty()
            || meta.output_logits_name.is_empty()
        {
            return Err("Invalid ONNX graph names".into());
        }

        let vocab_text =
            std::fs::read_to_string(pack_dir.join("vocab.txt")).map_err(|e| format!("vocab.txt: {e}"))?;
        let vocabulary: Vec<String> = vocab_text
            .split('\n')
            .map(|line| line.strip_suffix('\r').unwrap_or(line).to_string())
            .collect();
        if vocabulary.is_empty() || vocabulary.len() > 2_000_000 {
            return Err("Invalid model vocabulary".into());
        }
        let max_id = meta
            .bos_token_id
            .max(meta.eos_token_id)
            .max(meta.unknown_token_id);
        if max_id as usize >= vocabulary.len() {
            return Err("Vocabulary IDs are invalid".into());
        }
        let mut token_ids: HashMap<String, i32> = HashMap::with_capacity(vocabulary.len() * 2);
        for (index, token) in vocabulary.iter().enumerate() {
            if token_ids.insert(token.clone(), index as i32).is_some() {
                return Err("Vocabulary contains duplicate tokens".into());
            }
        }
        let direction_id = *token_ids
            .get(&meta.direction_token)
            .ok_or("Pack direction token is missing from vocabulary")?;

        let env = Environment::builder()
            .with_name("tys-legacy")
            .build()
            .map_err(|e| format!("ONNX Runtime environment: {e}"))?
            .into_arc();
        let session = open_model(&env, &pack_dir.join("model.onnx"))?;
        // Exact input set, mirroring Kotlin checkModelLoads' set equality.
        let input_names: Vec<&str> = session.inputs.iter().map(|i| i.name.as_str()).collect();
        if input_names.len() != 2
            || !input_names.contains(&meta.input_ids_name.as_str())
            || !input_names.contains(&meta.attention_mask_name.as_str())
        {
            return Err("ONNX graph inputs do not match the pack contract".into());
        }
        if !session
            .outputs
            .iter()
            .any(|o| o.name == meta.output_logits_name)
        {
            return Err("Model output does not match pack metadata".into());
        }

        Ok(Self {
            meta,
            token_ids,
            vocabulary,
            direction_id,
            session,
        })
    }

    /// Graph names this pack declares (input ids, attention mask, logits).
    pub fn declared_names(&self) -> (&str, &str, &str) {
        (
            &self.meta.input_ids_name,
            &self.meta.attention_mask_name,
            &self.meta.output_logits_name,
        )
    }

    /// Greedy argmax decode, exactly like `LoadedModel.translate` (the
    /// Kotlin per-step `ensureActive` hook is dropped: the loop is bounded
    /// by `maxNewTokens <= 256` and this call is already off the UI thread).
    pub fn translate(&self, text: &str) -> Result<String, String> {
        let words = self.tokenize(text);
        let mut prompt: Vec<i64> = Vec::with_capacity(words.len() + 2);
        prompt.push(self.meta.bos_token_id as i64);
        prompt.push(self.direction_id as i64);
        prompt.extend(words.iter().map(|&w| w as i64));
        if prompt.len() > 512 {
            return Err("Input text exceeds the model context window".into());
        }
        let mut generated: Vec<i32> = Vec::new();
        for _ in 0..self.meta.max_new_tokens {
            let mut ids: Vec<i64> = prompt.clone();
            ids.extend(generated.iter().map(|&g| g as i64));
            let mask = vec![1i64; ids.len()];
            let input = ArrayD::from_shape_vec(IxDyn(&[1, ids.len()]), ids.clone())
                .map_err(|e| format!("input shape: {e}"))?;
            let attention = ArrayD::from_shape_vec(IxDyn(&[1, mask.len()]), mask)
                .map_err(|e| format!("attention shape: {e}"))?;
            let input_cow = CowArray::from(input);
            let attention_cow = CowArray::from(attention);
            let mut values: Vec<Value> = Vec::new();
            for graph_input in &self.session.inputs {
                let value = if graph_input.name == self.meta.input_ids_name {
                    Value::from_array(self.session.allocator(), &input_cow)
                } else if graph_input.name == self.meta.attention_mask_name {
                    Value::from_array(self.session.allocator(), &attention_cow)
                } else {
                    return Err(format!("unexpected model input {}", graph_input.name));
                }
                .map_err(|e| format!("input value: {e}"))?;
                values.push(value);
            }
            let outputs = self
                .session
                .run(values)
                .map_err(|e| format!("model run: {e}"))?;
            let logits_index = self
                .session
                .outputs
                .iter()
                .position(|o| o.name == self.meta.output_logits_name)
                .ok_or("Model did not return logits")?;
            let next = self.next_token(&outputs[logits_index], ids.len())?;
            if next == self.meta.eos_token_id {
                return self.decode(&generated);
            }
            if next as usize >= self.vocabulary.len() {
                return Err("Model generated an invalid token id".into());
            }
            generated.push(next);
        }
        self.decode(&generated)
    }

    /// Greedy WordPiece tokenize: NFKC + lowercase, CJK/punctuation-aware
    /// word splitting, longest-match with `##` continuations, unknown for
    /// failures and words over 100 UTF-16 units.
    fn tokenize(&self, input: &str) -> Vec<i32> {
        let mut tokens: Vec<i32> = Vec::new();
        let normalized: String = input.nfkc().collect::<String>().to_lowercase();
        for word in split_words(&normalized) {
            if word.encode_utf16().count() > 100 {
                tokens.push(self.meta.unknown_token_id);
                continue;
            }
            let chars: Vec<char> = word.chars().collect();
            let mut start = 0usize;
            let mut pieces: Vec<i32> = Vec::new();
            let mut failed = false;
            while start < chars.len() {
                let mut end = chars.len();
                let mut found: Option<i32> = None;
                while end > start {
                    let raw: String = chars[start..end].iter().collect();
                    let candidate = if start == 0 {
                        raw.clone()
                    } else {
                        format!("##{raw}")
                    };
                    if let Some(&id) = self.token_ids.get(&candidate) {
                        found = Some(id);
                        break;
                    }
                    end -= 1;
                }
                match found {
                    None => {
                        failed = true;
                        break;
                    }
                    Some(id) => {
                        pieces.push(id);
                        start = end;
                    }
                }
            }
            if failed {
                tokens.push(self.meta.unknown_token_id);
            } else {
                tokens.extend(pieces);
            }
        }
        tokens
    }

    fn decode(&self, ids: &[i32]) -> Result<String, String> {
        let mut out = String::new();
        for &id in ids {
            let token = match self.vocabulary.get(id as usize) {
                Some(t) => t,
                None => continue,
            };
            if let Some(rest) = token.strip_prefix("##") {
                out.push_str(rest);
            } else {
                let mut chars = token.chars();
                let first = chars.next();
                if token.chars().count() == 1 && first.map(is_punctuation).unwrap_or(false) {
                    out.push_str(token);
                } else {
                    if !out.is_empty() && !first.map(is_cjk).unwrap_or(false) {
                        out.push(' ');
                    }
                    out.push_str(token);
                }
            }
        }
        Ok(out.trim().to_string())
    }

    /// Argmax over the correct logits row, mirroring the Kotlin shape logic.
    fn next_token(&self, value: &Value, sequence_length: usize) -> Result<i32, String> {
        let tensor = value
            .try_extract::<f32>()
            .map_err(|e| format!("logits: {e}"))?;
        let view = tensor.view();
        let shape = view.shape().to_vec();
        let vocab_size = self.vocabulary.len();
        if shape.is_empty() || *shape.last().unwrap() != vocab_size {
            return Err("Unexpected logits tensor shape".into());
        }
        let row_offset: usize = if shape.len() == 2 && shape[0] == 1 {
            0
        } else if shape.len() == 3 && shape[0] == 1 && shape[1] >= sequence_length {
            (sequence_length - 1) * vocab_size
        } else {
            return Err("Expected [1, sequence, vocabulary] logits".into());
        };
        if view.len() < row_offset + vocab_size {
            return Err("Logits tensor is truncated".into());
        }
        let values = view
            .as_slice()
            .ok_or("Logits tensor is not contiguous")?;
        let mut best = 0usize;
        let mut best_score = f32::NEG_INFINITY;
        for i in 0..vocab_size {
            let score = values[row_offset + i];
            if score > best_score {
                best = i;
                best_score = score;
            }
        }
        if !best_score.is_finite() {
            return Err("Model returned non-finite logits".into());
        }
        Ok(best as i32)
    }
}

/// Splits on whitespace; keeps CJK and punctuation as standalone tokens —
/// port of `splitWords` (Character.getType categories via
/// unicode-general-category).
fn split_words(input: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut current = String::new();
    for cp in input.chars() {
        let c = cp as u32;
        let category = get_general_category(cp);
        let is_cjk = (0x3400..=0x9FFF).contains(&c)
            || (0xF900..=0xFAFF).contains(&c)
            || (0x20000..=0x2FA1F).contains(&c);
        let punctuation = matches!(
            category,
            GeneralCategory::ConnectorPunctuation
                | GeneralCategory::DashPunctuation
                | GeneralCategory::OpenPunctuation
                | GeneralCategory::ClosePunctuation
                | GeneralCategory::OtherPunctuation
                | GeneralCategory::InitialPunctuation
                | GeneralCategory::FinalPunctuation
        );
        // Java's Character.isWhitespace excludes the non-breaking space
        // variants that Rust's White_Space property includes.
        if cp.is_whitespace() && !matches!(cp, '\u{00A0}' | '\u{2007}' | '\u{202F}') {
            if !current.is_empty() {
                out.push(std::mem::take(&mut current));
            }
        } else if is_cjk {
            if !current.is_empty() {
                out.push(std::mem::take(&mut current));
            }
            out.push(cp.to_string());
        } else if punctuation {
            if !current.is_empty() {
                out.push(std::mem::take(&mut current));
            }
            out.push(cp.to_string());
        } else {
            current.push(cp);
        }
    }
    if !current.is_empty() {
        out.push(current);
    }
    out
}

/// Kotlin `isPunctuation` for a single-character token: the five punctuation
/// categories (no quote categories on this path).
fn is_punctuation(c: char) -> bool {
    matches!(
        get_general_category(c),
        GeneralCategory::ConnectorPunctuation
            | GeneralCategory::DashPunctuation
            | GeneralCategory::OpenPunctuation
            | GeneralCategory::ClosePunctuation
            | GeneralCategory::OtherPunctuation
    )
}

/// Kotlin `isCjk(Char?)`: BMP CJK ranges only (the decode path).
fn is_cjk(c: char) -> bool {
    let c = c as u32;
    (0x3400..=0x9FFF).contains(&c) || (0xF900..=0xFAFF).contains(&c)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn split_words_separates_cjk_and_punctuation() {
        let words = split_words("你好,world");
        assert_eq!(words, vec!["你", "好", ",", "world"]);
        let spaced = split_words("hi there");
        assert_eq!(spaced, vec!["hi", "there"]);
    }

    #[test]
    fn punctuation_and_cjk_classification_matches_kotlin() {
        assert!(is_punctuation(','));
        assert!(is_punctuation('.'));
        assert!(!is_punctuation('a'));
        assert!(is_cjk('中'));
        assert!(!is_cjk('a'));
        // U+20000 is CJK for splitting but NOT for the decode path.
        assert!(!is_cjk('\u{20000}'));
        let split = split_words("a\u{20000}b");
        assert_eq!(split, vec!["a", "\u{20000}", "b"]);
    }

    #[test]
    fn nfkc_lowercase_matches_java_normalizer() {
        // NFKC folds fullwidth forms; lowercasing is locale-independent.
        let out: String = "ＡＢＣ Hello".nfkc().collect::<String>().to_lowercase();
        assert_eq!(out, "abc hello");
    }
}
