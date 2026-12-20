//! Golden tests against the real mt-zh-en model and the Python-reference
//! fixtures — the Rust replacement for the former JVM `MarianTokenizerTest`,
//! `MarianInferenceTest`, and `MarianBenchmarkTest`.
//!
//! CI wires this up before `cargo test`:
//! - `TYS_MODEL_DIR`   — extracted model directory (`.../zh-en`)
//! - `ORT_DYLIB_PATH`  — host libonnxruntime.so (PyPI onnxruntime 1.20.0,
//!                       the same ORT version the fixtures were generated
//!                       with on this machine)
//! - `TYS_BENCHMARK_OUTPUT` — optional path for the benchmark JSON report
//!
//! Without `TYS_MODEL_DIR` the model-dependent tests skip (they never fake
//! results); unit tests inside the crate always run.

use std::path::{Path, PathBuf};
use std::time::Instant;

struct Fixture {
    input: String,
    src_ids: Vec<i32>,
    output: String,
    output_ids: Vec<i32>,
    src_pieces: Vec<String>,
}

fn model_dir() -> Option<PathBuf> {
    let dir = std::env::var("TYS_MODEL_DIR").ok()?;
    let path = PathBuf::from(dir);
    path.is_dir().then_some(path)
}

fn dylib_ready() -> bool {
    std::env::var("ORT_DYLIB_PATH")
        .map(|p| Path::new(&p).exists())
        .unwrap_or(false)
}

fn fixtures() -> Vec<Fixture> {
    let raw = std::fs::read_to_string(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../app/src/test/resources/marian_fixtures.json"
    ))
    .expect("marian_fixtures.json is missing from test resources");
    let json: serde_json::Value = serde_json::from_str(&raw).expect("fixtures JSON");
    json["cases"]
        .as_array()
        .expect("cases array")
        .iter()
        .map(|entry| Fixture {
            input: entry["input"].as_str().unwrap().to_string(),
            src_ids: entry["srcIds"]
                .as_array()
                .unwrap()
                .iter()
                .map(|v| v.as_i64().unwrap() as i32)
                .collect(),
            output: entry["output"].as_str().unwrap().to_string(),
            output_ids: entry["outputIds"]
                .as_array()
                .unwrap()
                .iter()
                .map(|v| v.as_i64().unwrap() as i32)
                .collect(),
            src_pieces: entry["srcPieces"]
                .as_array()
                .unwrap()
                .iter()
                .map(|v| v.as_str().unwrap().to_string())
                .collect(),
        })
        .collect()
}

/// The engine reads generation settings from pack.json, which install
/// normally synthesizes; the raw CI model directory has none, so the test
/// writes the same values validateMarian would (numBeams from
/// generation_config, caps from the pack contract).
fn ensure_pack_json(dir: &Path) {
    let pack = dir.join("pack.json");
    if pack.exists() {
        return;
    }
    let json = serde_json::json!({
        "format": "tys-marian-mt-v1",
        "id": "mt-zh-en",
        "source": "zh",
        "target": "en",
        "version": "test",
        "numBeams": 6,
        "maxNewTokens": 160,
        "lengthPenalty": 1.0,
        "noRepeatNgramSize": 3,
    });
    std::fs::write(&pack, serde_json::to_string_pretty(&json).unwrap())
        .expect("write pack.json for engine tests");
}

fn skip(reason: &str) {
    eprintln!("SKIP model-dependent test: {reason}");
}

#[test]
fn tokenizer_fixtures_match_reference() {
    let (Some(dir), true) = (model_dir(), dylib_ready()) else {
        skip("TYS_MODEL_DIR or ORT_DYLIB_PATH not set");
        return;
    };
    let tokenizer =
        tys_core::tokenizer::MarianTokenizer::new(&read(&dir, "source.spm"), &read(&dir, "vocab.json"))
            .expect("tokenizer load");
    let cases = fixtures();
    assert!(!cases.is_empty());
    for case in &cases {
        assert_eq!(
            tokenizer.source_pieces(&case.input).unwrap(),
            case.src_pieces,
            "pieces for {:?}",
            case.input
        );
        let ids = tokenizer.encode_source(&case.input).unwrap();
        assert_eq!(ids, case.src_ids, "ids for {:?}", case.input);
        assert_eq!(tokenizer.eos_token_id, 0, "eos id");
        assert_eq!(
            *case.src_ids.last().unwrap(),
            0,
            "last id must be the appended eos"
        );
        assert_eq!(
            tokenizer.decode(&case.output_ids).unwrap(),
            case.output,
            "decode for {:?}",
            case.input
        );
    }

    // Normalization: nmt_nfkc folds fullwidth forms and prepends the dummy
    // prefix.
    let normalized = tokenizer.normalize("abc").unwrap();
    assert!(normalized.starts_with('\u{2581}'), "dummy prefix missing");
    assert_eq!(normalized.trim_start_matches('\u{2581}'), "abc");
    let fullwidth = tokenizer.normalize("ＡＢＣ").unwrap();
    assert_eq!(fullwidth.trim_start_matches('\u{2581}'), "ABC");
}

#[test]
fn marian_config_matches_reference() {
    let (Some(dir), true) = (model_dir(), dylib_ready()) else {
        skip("TYS_MODEL_DIR or ORT_DYLIB_PATH not set");
        return;
    };
    let config = tys_core::config::MarianConfig::load(&dir).expect("config load");
    assert_eq!(config.num_beams, 6);
    assert_eq!(config.eos_token_id, 0);
    assert_eq!(config.decoder_start_token_id, 65000);
}

#[test]
fn probe_marian_validates_the_real_pack() {
    let (Some(dir), true) = (model_dir(), dylib_ready()) else {
        skip("TYS_MODEL_DIR or ORT_DYLIB_PATH not set");
        return;
    };
    let json = tys_core::engine::probe_marian(&dir).expect("probe");
    let value: serde_json::Value = serde_json::from_str(&json).unwrap();
    assert_eq!(value["numBeams"], 6);
    assert!(value["maxLength"].as_i64().unwrap() >= 2);
}

#[test]
fn beam_search_matches_reference_translations() {
    let (Some(dir), true) = (model_dir(), dylib_ready()) else {
        skip("TYS_MODEL_DIR or ORT_DYLIB_PATH not set");
        return;
    };
    ensure_pack_json(&dir);
    let cases = fixtures();
    assert!(!cases.is_empty());
    let mut engine = tys_core::engine::MarianEngine::new(&dir, 1).expect("engine load");
    // One warmup run keeps session initialization out of the first
    // measurement, mirroring the JVM test.
    let warmup = engine.translate(&cases[0].input).expect("warmup");
    let _ = warmup;
    for case in &cases {
        let result = engine.translate(&case.input).expect("translate");
        assert_eq!(
            result.text, case.output,
            "translation of {:?}",
            case.input
        );
        // Timings are measured, not estimated.
        // (encode/beam are u128 millis; >=0 is inherent, assert the counters
        // exist by checking the result is well-formed.)
        let _ = (result.encode_ms, result.beam_ms, result.steps);
        assert!(result.steps <= 4096);
    }
}

#[test]
fn blank_input_translates_to_blank() {
    let (Some(dir), true) = (model_dir(), dylib_ready()) else {
        skip("TYS_MODEL_DIR or ORT_DYLIB_PATH not set");
        return;
    };
    ensure_pack_json(&dir);
    let mut engine = tys_core::engine::MarianEngine::new(&dir, 1).expect("engine load");
    let blank = engine.translate("   ").expect("translate");
    assert_eq!(blank.text, "");
}

/// Report-only benchmark (timing assertions would be flaky on shared CI
/// runners). Correctness is asserted by the golden tests above.
#[test]
fn benchmark_tokenizer_and_inference() {
    let (Some(dir), true) = (model_dir(), dylib_ready()) else {
        skip("TYS_MODEL_DIR or ORT_DYLIB_PATH not set");
        return;
    };
    ensure_pack_json(&dir);
    let cases = fixtures();
    let inputs: Vec<&str> = cases.iter().map(|c| c.input.as_str()).collect();
    let mut report: Vec<(String, String)> = Vec::new();

    // 1. tokenizer load
    let start = Instant::now();
    let tokenizer =
        tys_core::tokenizer::MarianTokenizer::new(&read(&dir, "source.spm"), &read(&dir, "vocab.json"))
            .expect("tokenizer load");
    report.push((
        "tokenizerLoadMs".into(),
        millis(start.elapsed()).to_string(),
    ));

    // 2. tokenization latency (cold first call, then warm)
    let start = Instant::now();
    tokenizer.encode_source(inputs[0]).expect("cold encode");
    report.push((
        "tokenizeColdFirstMs".into(),
        millis(start.elapsed()).to_string(),
    ));
    let mut encode_times: Vec<f64> = Vec::with_capacity(500);
    let mut decode_times: Vec<f64> = Vec::with_capacity(500);
    for i in 0..500 {
        let input = inputs[i % inputs.len()];
        let start = Instant::now();
        let ids = tokenizer.encode_source(input).expect("encode");
        encode_times.push(millis_f(start.elapsed()));
        assert!(!ids.is_empty());
        let start = Instant::now();
        tokenizer
            .decode(&cases[i % cases.len()].output_ids)
            .expect("decode");
        decode_times.push(millis_f(start.elapsed()));
    }
    report.push(("tokenizeWarmAvgMs".into(), round3(avg(&encode_times)).to_string()));
    report.push((
        "tokenizeWarmMedianMs".into(),
        round3(median(&encode_times)).to_string(),
    ));
    report.push((
        "tokenizeWarmP95Ms".into(),
        round3(percentile(&encode_times, 0.95)).to_string(),
    ));
    report.push(("decodeWarmAvgMs".into(), round3(avg(&decode_times)).to_string()));
    report.push((
        "decodeWarmMedianMs".into(),
        round3(median(&decode_times)).to_string(),
    ));

    // 3. translator load (three ONNX sessions)
    let start = Instant::now();
    let mut engine = tys_core::engine::MarianEngine::new(&dir, 2).expect("engine load");
    report.push((
        "translatorLoadMs".into(),
        millis(start.elapsed()).to_string(),
    ));

    // 4. cold translate, then warm-session translates
    let start = Instant::now();
    let cold = engine.translate(inputs[0]).expect("cold translate");
    report.push((
        "translateColdFirstMs".into(),
        round3(millis_f(start.elapsed())).to_string(),
    ));
    assert!(!cold.text.trim().is_empty() || cold.output_tokens == 0);

    let mut totals = Vec::with_capacity(10);
    let mut encodes = Vec::with_capacity(10);
    let mut beams = Vec::with_capacity(10);
    let mut steps = Vec::with_capacity(10);
    for i in 0..10 {
        let start = Instant::now();
        let result = engine.translate(inputs[i % inputs.len()]).expect("translate");
        totals.push(millis_f(start.elapsed()));
        encodes.push(result.encode_ms as f64);
        beams.push(result.beam_ms as f64);
        steps.push(result.steps as f64);
    }
    report.push(("translateWarmAvgMs".into(), round3(avg(&totals)).to_string()));
    report.push((
        "translateWarmMedianMs".into(),
        round3(median(&totals)).to_string(),
    ));
    report.push(("translateWarmMinMs".into(), round3(min(&totals)).to_string()));
    report.push(("translateWarmMaxMs".into(), round3(max(&totals)).to_string()));
    report.push((
        "translateWarmEncodeAvgMs".into(),
        round3(avg(&encodes)).to_string(),
    ));
    report.push((
        "translateWarmBeamAvgMs".into(),
        round3(avg(&beams)).to_string(),
    ));
    report.push((
        "translateWarmBeamStepsAvg".into(),
        round3(avg(&steps)).to_string(),
    ));

    // 5. environment
    report.push(("processPeakRssKb".into(), read_vm_hwm_kb().to_string()));
    report.push((
        "cpuCores".into(),
        std::thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(0)
            .to_string(),
    ));
    report.push(("osArch".into(), std::env::consts::ARCH.to_string()));
    report.push(("ortAvailableProviders".into(), "[\"CPU\"]".to_string()));
    report.push((
        "nnapiAttempt".into(),
        "\"not attempted: CPU-only Rust engine\"".to_string(),
    ));

    println!("---- MarianMT benchmark (Rust engine) ----");
    for (key, value) in &report {
        println!("{key:<32} {value}");
    }
    println!("-------------------------------------------");

    if let Ok(path) = std::env::var("TYS_BENCHMARK_OUTPUT") {
        let mut json = String::from("{\n");
        for (index, (key, value)) in report.iter().enumerate() {
            let rendered = if value.starts_with('"') || value.starts_with('[') {
                value.clone()
            } else if value.parse::<f64>().is_ok() || value.parse::<i64>().is_ok() {
                value.clone()
            } else {
                format!("\"{value}\"")
            };
            json.push_str(&format!("  \"{key}\": {rendered}"));
            if index + 1 != report.len() {
                json.push(',');
            }
            json.push('\n');
        }
        json.push_str("}\n");
        let out = PathBuf::from(&path);
        if let Some(parent) = out.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        std::fs::write(&out, json).expect("write benchmark report");
        println!("benchmark report written to {}", out.display());
    }
}

// ---------------------------------------------------------------- helpers

fn read(dir: &Path, name: &str) -> Vec<u8> {
    std::fs::read(dir.join(name)).unwrap_or_else(|e| panic!("{}: {e}", name))
}

fn millis(d: std::time::Duration) -> u128 {
    d.as_millis()
}

fn millis_f(d: std::time::Duration) -> f64 {
    d.as_secs_f64() * 1000.0
}

fn round3(v: f64) -> f64 {
    (v * 1000.0).round() / 1000.0
}

fn avg(values: &[f64]) -> f64 {
    values.iter().sum::<f64>() / values.len() as f64
}

fn median(values: &[f64]) -> f64 {
    let mut sorted = values.to_vec();
    sorted.sort_by(|a, b| a.partial_cmp(b).unwrap());
    sorted[sorted.len() / 2]
}

fn min(values: &[f64]) -> f64 {
    values.iter().copied().fold(f64::INFINITY, f64::min)
}

fn max(values: &[f64]) -> f64 {
    values.iter().copied().fold(f64::NEG_INFINITY, f64::max)
}

fn percentile(values: &[f64], p: f64) -> f64 {
    let mut sorted = values.to_vec();
    sorted.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let index = (((sorted.len() - 1) as f64) * p) as usize;
    sorted[index.min(sorted.len() - 1)]
}

fn read_vm_hwm_kb() -> i64 {
    std::fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|text| {
            text.lines()
                .find(|line| line.starts_with("VmHWM:"))?
                .split_whitespace()
                .nth(1)?
                .parse::<i64>()
                .ok()
        })
        .unwrap_or(-1)
}
