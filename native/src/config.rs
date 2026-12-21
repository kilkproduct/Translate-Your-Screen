//! JSON configuration loading for both pack formats: the Marian MT export
//! (`config.json` + `generation_config.json` + `pack.json` synthesis) and
//! the legacy wordpiece ONNX pack (`pack.json`). Validation mirrors the
//! previous Kotlin `MarianConfig` / `InstalledPack` contracts.

use serde::Deserialize;
use std::path::Path;

/// Parsed `config.json` + `generation_config.json` of a MarianMT ONNX
/// export, validated against what the ONNX graphs actually implement.
#[derive(Debug, Clone)]
pub struct MarianConfig {
    pub vocab_size: i32,
    pub decoder_start_token_id: i32,
    pub eos_token_id: i32,
    pub pad_token_id: i32,
    pub num_beams: i32,
    pub max_length: i32,
    pub bad_word_ids: Vec<Vec<i32>>,
}

impl MarianConfig {
    pub fn load(pack_dir: &Path) -> Result<Self, String> {
        let config: serde_json::Value = read_json(&pack_dir.join("config.json"))?;
        let generation: serde_json::Value = read_json(&pack_dir.join("generation_config.json"))?;

        let model_type = config
            .get("model_type")
            .and_then(|v| v.as_str())
            .unwrap_or("");
        if model_type != "marian" && model_type != "opus-mt" && config.get("decoder_start_token_id").is_none() {
            return Err("config.json does not describe a MarianMT model".into());
        }
        let vocab_size = int_field(&config, "vocab_size")?;
        if !(1_000..=1_000_000).contains(&vocab_size) {
            return Err("config.json vocab_size is implausible".into());
        }
        let decoder_start = int_field(&config, "decoder_start_token_id")?;
        let eos = int_field(&config, "eos_token_id")?;
        let pad = int_field(&config, "pad_token_id")?;
        if !(0..vocab_size).contains(&decoder_start)
            || !(0..vocab_size).contains(&eos)
            || !(0..vocab_size).contains(&pad)
        {
            return Err("config.json token ids are out of range".into());
        }
        let num_beams = generation
            .get("num_beams")
            .and_then(|v| v.as_i64())
            .unwrap_or(1) as i32;
        let max_length = generation
            .get("max_length")
            .and_then(|v| v.as_i64())
            .unwrap_or(512) as i32;
        if !(1..=16).contains(&num_beams) {
            return Err("generation_config num_beams is unsupported".into());
        }
        if !(1..=2048).contains(&max_length) {
            return Err("generation_config max_length is unsupported".into());
        }
        let mut bad_word_ids = Vec::new();
        if let Some(bad_words) = generation.get("bad_words_ids").and_then(|v| v.as_array()) {
            for entry in bad_words {
                let ids = entry
                    .as_array()
                    .ok_or("bad_words_ids entries must be arrays")?
                    .iter()
                    .map(|v| v.as_i64().map(|i| i as i32).ok_or("bad_words_ids id is not an int"))
                    .collect::<Result<Vec<_>, _>>()?;
                if ids.is_empty() {
                    return Err("bad_words_ids contains an empty entry".into());
                }
                bad_word_ids.push(ids);
            }
        }
        Ok(Self {
            vocab_size,
            decoder_start_token_id: decoder_start,
            eos_token_id: eos,
            pad_token_id: pad,
            num_beams,
            max_length,
            bad_word_ids,
        })
    }
}

/// `pack.json` fields the engine needs for the Marian path.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MarianPackMeta {
    #[serde(default)]
    pub num_beams: i32,
    #[serde(default)]
    pub max_new_tokens: i32,
    #[serde(default = "default_length_penalty")]
    pub length_penalty: f32,
    #[serde(default = "default_no_repeat")]
    pub no_repeat_ngram_size: i32,
}

fn default_length_penalty() -> f32 {
    1.0
}
fn default_no_repeat() -> i32 {
    3
}

/// `pack.json` fields the engine needs for the legacy wordpiece path.
/// Mirrors `InstalledPack.parse`: graph names are optional with the same
/// defaults, and `directionToken` is a vocabulary token string that the
/// loader resolves to an id through vocab.txt.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LegacyPackMeta {
    #[serde(default = "default_input_ids_name")]
    pub input_ids_name: String,
    #[serde(default = "default_attention_mask_name")]
    pub attention_mask_name: String,
    #[serde(default = "default_output_logits_name")]
    pub output_logits_name: String,
    pub bos_token_id: i32,
    pub direction_token: String,
    pub eos_token_id: i32,
    pub unknown_token_id: i32,
    pub max_new_tokens: i32,
}

fn default_input_ids_name() -> String {
    "input_ids".into()
}
fn default_attention_mask_name() -> String {
    "attention_mask".into()
}
fn default_output_logits_name() -> String {
    "logits".into()
}

#[derive(Debug, Clone, Deserialize)]
pub struct PackJson {
    pub format: String,
    #[serde(flatten)]
    pub rest: serde_json::Map<String, serde_json::Value>,
}

pub fn read_json(path: &Path) -> Result<serde_json::Value, String> {
    let bytes = std::fs::read(path).map_err(|e| format!("{}: {e}", path.display()))?;
    serde_json::from_slice(&bytes).map_err(|e| format!("{}: {e}", path.display()))
}

pub fn int_field(value: &serde_json::Value, key: &str) -> Result<i32, String> {
    value
        .get(key)
        .and_then(|v| v.as_i64())
        .and_then(|v| i32::try_from(v).ok())
        .ok_or_else(|| format!("missing integer field {key}"))
}

pub const MARIAN_FORMAT: &str = "tys-marian-mt-v1";
pub const LEGACY_FORMAT: &str = "tys-causal-wordpiece-onnx-v1";

pub fn pack_format(pack_dir: &Path) -> Result<String, String> {
    let pack = read_json(&pack_dir.join("pack.json"))?;
    pack.get("format")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string())
        .ok_or_else(|| "pack.json is missing format".to_string())
}

pub fn marian_pack_meta(pack_dir: &Path) -> Result<MarianPackMeta, String> {
    let pack = read_json(&pack_dir.join("pack.json"))?;
    let format = pack
        .get("format")
        .and_then(|v| v.as_str())
        .unwrap_or_default();
    if format != MARIAN_FORMAT {
        return Err(format!("expected {MARIAN_FORMAT} pack, got {format:?}"));
    }
    serde_json::from_value(pack.clone()).map_err(|e| format!("pack.json: {e}"))
}

pub fn legacy_pack_meta(pack_dir: &Path) -> Result<LegacyPackMeta, String> {
    let pack = read_json(&pack_dir.join("pack.json"))?;
    let format = pack
        .get("format")
        .and_then(|v| v.as_str())
        .unwrap_or_default();
    if format != LEGACY_FORMAT {
        return Err(format!("expected {LEGACY_FORMAT} pack, got {format:?}"));
    }
    serde_json::from_value(pack).map_err(|e| format!("pack.json: {e}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn marian_pack_meta_reads_generation_settings() {
        let dir = std::env::temp_dir().join(format!("tys-pack-meta-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(
            dir.join("pack.json"),
            r#"{"format":"tys-marian-mt-v1","id":"mt-zh-en","numBeams":6,"maxNewTokens":160,"lengthPenalty":1.0,"noRepeatNgramSize":3}"#,
        )
        .unwrap();
        let meta = marian_pack_meta(&dir).unwrap();
        assert_eq!(meta.num_beams, 6);
        assert_eq!(meta.max_new_tokens, 160);
        assert_eq!(meta.length_penalty, 1.0);
        assert_eq!(meta.no_repeat_ngram_size, 3);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn pack_format_must_match() {
        let dir = std::env::temp_dir().join(format!("tys-pack-fmt-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("pack.json"), r#"{"format":"something-else"}"#).unwrap();
        assert!(marian_pack_meta(&dir).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn legacy_meta_requires_all_graph_fields() {
        let dir = std::env::temp_dir().join(format!("tys-pack-legacy-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(
            dir.join("pack.json"),
            r#"{"format":"tys-causal-wordpiece-onnx-v1","inputIdsName":"input_ids","attentionMaskName":"attention_mask","outputLogitsName":"logits","bosTokenId":101,"directionToken":">>zh<<","eosTokenId":102,"unknownTokenId":100,"maxNewTokens":128}"#,
        )
        .unwrap();
        let meta = legacy_pack_meta(&dir).unwrap();
        assert_eq!(meta.eos_token_id, 102);
        assert_eq!(meta.max_new_tokens, 128);
        assert_eq!(meta.direction_token, ">>zh<<");
        assert_eq!(meta.input_ids_name, "input_ids");
        let _ = std::fs::remove_dir_all(&dir);
    }
}
