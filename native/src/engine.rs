//! MarianMT engine: ONNX session setup plus the beam-search ported
//! faithfully from the previous Kotlin `MarianTranslator`, itself a port of
//! the verified Python reference that mirrors HF transformers 4.57
//! `_beam_search` at batch 1 (Apache-2.0, see licenses/NOTICE.md).
//!
//! The JNI layer must set `ORT_DYLIB_PATH` (via `std::env::set_var`) before
//! the first engine is constructed so ort's `load-dynamic` links against the
//! libonnxruntime.so shipped inside the onnxruntime-android AAR.

use crate::config::{marian_pack_meta, MarianConfig};
use crate::tokenizer::MarianTokenizer;
use ndarray::{ArrayD, CowArray, IxDyn};
use ort::environment::Environment;
use ort::GraphOptimizationLevel;
use ort::{Session, SessionBuilder};
use ort::value::Value;
use std::cmp::Ordering;
use std::collections::HashSet;
use std::path::Path;
use std::sync::Arc;
use std::time::Instant;

const LENGTH_PENALTY_DEFAULT: f64 = 1.0;
const MAX_NEW_TOKENS: i32 = 160;

/// Per-translation timings returned to Kotlin for `PipelineTelemetry`
/// (`mtEncode` / `mtBeam` stage names).
#[derive(Debug, Clone)]
pub struct TranslationResult {
    pub text: String,
    pub encode_ms: u128,
    pub beam_ms: u128,
    pub steps: usize,
    pub source_tokens: usize,
    pub output_tokens: usize,
}

#[derive(Clone)]
struct Candidate {
    score: f64,
    beam: usize,
    token: i32,
}

/// CANDIDATE_ORDER: score descending, then beam ascending, then token ascending.
fn candidate_order(a: &Candidate, b: &Candidate) -> Ordering {
    b.score
        .partial_cmp(&a.score)
        .unwrap_or(Ordering::Equal)
        .then(a.beam.cmp(&b.beam))
        .then(a.token.cmp(&b.token))
}

/// One named KV cache slot with row-major `[beams, heads, len, dim]`
/// storage, mirroring the Kotlin `KVSlot` (tile / gather / updateFrom).
struct KvSlot {
    /// Feed name (`past_key_values.*`), as the graphs declare it.
    feed_name: String,
    /// Matching first-pass output name (`present.*`).
    out_name: String,
    shape: Vec<usize>,
    data: Vec<f32>,
    is_encoder: bool,
}

impl KvSlot {
    fn block_size(&self) -> usize {
        self.shape[1] * self.shape[2] * self.shape[3]
    }

    fn tile(&mut self, beams: usize) -> Result<(), String> {
        if self.shape[0] == beams {
            return Ok(());
        }
        if self.shape[0] != 1 {
            return Err(format!(
                "Cannot tile KV cache from {} rows to {beams}",
                self.shape[0]
            ));
        }
        let block = self.block_size();
        let mut tiled = Vec::with_capacity(block * beams);
        for _ in 0..beams {
            tiled.extend_from_slice(&self.data[..block]);
        }
        self.data = tiled;
        self.shape[0] = beams;
        Ok(())
    }

    fn gather(&mut self, src_beams: &[usize]) {
        if self.shape[0] == src_beams.len() && src_beams.iter().enumerate().all(|(i, &b)| b == i) {
            return;
        }
        let block = self.block_size();
        let mut out = Vec::with_capacity(block * src_beams.len());
        for &b in src_beams {
            out.extend_from_slice(&self.data[b * block..(b + 1) * block]);
        }
        self.data = out;
        self.shape[0] = src_beams.len();
    }

    /// `updateFrom`: the step output replaces the slot wholesale.
    fn update_from(&mut self, shape: Vec<usize>, data: Vec<f32>) -> Result<(), String> {
        if shape.len() != 4 {
            return Err(format!("Unexpected KV shape {shape:?}"));
        }
        self.shape = shape;
        self.data = data;
        Ok(())
    }
}

pub struct MarianEngine {
    tokenizer: MarianTokenizer,
    config: MarianConfig,
    encoder: Session,
    decoder: Session,
    decoder_with_past: Session,
    num_beams: usize,
    pad_id: usize,
    eos_id: i32,
    start_id: i32,
    vocab_size: usize,
    length_penalty: f64,
    no_repeat_ngram: i32,
    num_threads: i32,
}

fn open_session(env: &Arc<Environment>, path: &Path, num_threads: i32) -> Result<Session, String> {
    SessionBuilder::new(env)
        .map_err(|e| format!("session builder: {e}"))?
        .with_optimization_level(GraphOptimizationLevel::Level3)
        .map_err(|e| format!("optimization level: {e}"))?
        .with_intra_threads(num_threads as i16)
        .map_err(|e| format!("intra-op threads: {e}"))?
        .with_model_from_file(path)
        .map_err(|e| format!("load {}: {e}", path.display()))
}

impl MarianEngine {
    pub fn new(pack_dir: &Path, num_threads: i32) -> Result<Self, String> {
        let tokenizer = MarianTokenizer::new(
            &std::fs::read(pack_dir.join("source.spm")).map_err(|e| format!("source.spm: {e}"))?,
            &std::fs::read(pack_dir.join("vocab.json")).map_err(|e| format!("vocab.json: {e}"))?,
        )?;
        let config = MarianConfig::load(pack_dir)?;
        let meta = marian_pack_meta(pack_dir)?;

        let env = Environment::builder()
            .with_name("tys-marian")
            .build()
            .map_err(|e| format!("ONNX Runtime environment: {e}"))?
            .into_arc();
        let encoder = open_session(&env, &pack_dir.join("encoder_model_int8.onnx"), num_threads)?;
        let decoder = open_session(&env, &pack_dir.join("decoder_model_int8.onnx"), num_threads)?;
        let decoder_with_past = open_session(
            &env,
            &pack_dir.join("decoder_with_past_model_int8.onnx"),
            num_threads,
        )?;
        if !decoder_with_past
            .inputs
            .iter()
            .any(|i| i.name.starts_with("past_key_values."))
        {
            return Err("decoder_with_past graph has no past_key_values inputs".into());
        }

        Ok(Self {
            tokenizer,
            config,
            encoder,
            decoder,
            decoder_with_past,
            num_beams: 0, // resolved lazily from config in translate()
            pad_id: 0,
            eos_id: 0,
            start_id: 0,
            vocab_size: 0,
            length_penalty: if meta.length_penalty.is_finite() && meta.length_penalty > 0.0 {
                meta.length_penalty as f64
            } else {
                LENGTH_PENALTY_DEFAULT
            },
            no_repeat_ngram: meta.no_repeat_ngram_size,
            num_threads,
        })
    }

    pub fn translate(&mut self, text: &str) -> Result<TranslationResult, String> {
        self.num_beams = self.config.num_beams as usize;
        self.pad_id = self.config.pad_token_id as usize;
        self.eos_id = self.config.eos_token_id;
        self.start_id = self.config.decoder_start_token_id;
        self.vocab_size = self.config.vocab_size as usize;
        if self.num_beams == 0 || self.pad_id >= self.vocab_size {
            return Err("Marian config has invalid beam/pad settings".into());
        }

        let encode_started = Instant::now();
        let source_ids = self.tokenizer.encode_source(text)?;
        if source_ids.len() <= 1 {
            // Nothing but the appended EOS: blank input must translate to blank.
            return Ok(TranslationResult {
                text: String::new(),
                encode_ms: 0,
                beam_ms: 0,
                steps: 0,
                source_tokens: 0,
                output_tokens: 0,
            });
        }
        if source_ids.len() > 512 {
            return Err("Marian source exceeds 512 tokens".into());
        }
        let source_length = source_ids.len();
        let encoder_hidden = self.run_encoder(&source_ids)?;
        let encode_ms = encode_started.elapsed().as_millis();

        let beam_started = Instant::now();
        let (tokens, steps) = self.beam_search(source_length, &encoder_hidden)?;
        let beam_ms = beam_started.elapsed().as_millis();
        let text_out = self.tokenizer.decode(&tokens)?;
        Ok(TranslationResult {
            text: text_out,
            encode_ms,
            beam_ms,
            steps,
            source_tokens: source_length,
            output_tokens: tokens.len(),
        })
    }

    fn run_encoder(&self, source_ids: &[i32]) -> Result<Vec<f32>, String> {
        let seq_len = source_ids.len();
        let ids = ArrayD::from_shape_vec(
            IxDyn(&[1, seq_len]),
            source_ids.iter().map(|&i| i as i64).collect::<Vec<_>>(),
        )
        .map_err(|e| format!("encoder ids shape: {e}"))?;
        let mask =
            ArrayD::from_shape_vec(IxDyn(&[1, seq_len]), vec![1i64; seq_len])
                .map_err(|e| format!("encoder mask shape: {e}"))?;
        let ids_cow = CowArray::from(ids);
        let mask_cow = CowArray::from(mask);
        let mut values: Vec<Value> = Vec::new();
        for input in &self.encoder.inputs {
            if input.name.contains("input_ids") {
                values.push(
                    Value::from_array(self.encoder.allocator(), &ids_cow)
                        .map_err(|e| format!("encoder ids value: {e}"))?,
                );
            } else if input.name.contains("attention") {
                values.push(
                    Value::from_array(self.encoder.allocator(), &mask_cow)
                        .map_err(|e| format!("encoder mask value: {e}"))?,
                );
            } else {
                return Err(format!("unexpected encoder input {}", input.name));
            }
        }
        let outputs = self
            .encoder
            .run(values)
            .map_err(|e| format!("encoder run: {e}"))?;
        let tensor = outputs[0]
            .try_extract::<f32>()
            .map_err(|e| format!("encoder output: {e}"))?;
        let view = tensor.view();
        let dims = view.shape().to_vec();
        if dims.len() != 3 || dims[0] != 1 {
            return Err(format!("Unexpected encoder output shape {dims:?}"));
        }
        Ok(view.iter().copied().collect())
    }

    /// Builds the first-pass KV caches: `present.*` outputs sorted, encoder
    /// state split out, batch row 0 read then tiled to `num_beams` rows.
    fn build_caches(
        decoder: &Session,
        outputs: &[Value],
        beams: usize,
        encoder_kind: bool,
    ) -> Result<Vec<KvSlot>, String> {
        let mut present: Vec<String> = decoder
            .outputs
            .iter()
            .map(|o| o.name.clone())
            .filter(|n| n.starts_with("present."))
            .collect();
        present.sort();
        let mut slots = Vec::new();
        for name in present {
            let is_encoder = name.contains(".encoder.");
            if is_encoder != encoder_kind {
                continue;
            }
            let index = decoder
                .outputs
                .iter()
                .position(|o| o.name == name)
                .ok_or_else(|| format!("missing output {name}"))?;
            let tensor = outputs[index]
                .try_extract::<f32>()
                .map_err(|e| format!("{name}: {e}"))?;
            let view = tensor.view();
            let dims = view.shape().to_vec();
            if dims.len() != 4 {
                return Err(format!("Unexpected KV shape {dims:?} for {name}"));
            }
            let block = dims[1] * dims[2] * dims[3];
            let data: Vec<f32> = view.iter().take(block).copied().collect();
            let mut slot = KvSlot {
                feed_name: name.replace("present.", "past_key_values."),
                out_name: name,
                shape: vec![1, dims[1], dims[2], dims[3]],
                data,
                is_encoder,
            };
            slot.tile(beams)?;
            slots.push(slot);
        }
        if slots.is_empty() {
            return Err(format!(
                "No {} KV outputs in first decoder pass",
                if encoder_kind { "encoder" } else { "decoder" }
            ));
        }
        Ok(slots)
    }

    fn beam_search(
        &mut self,
        source_length: usize,
        encoder_hidden: &[f32],
    ) -> Result<(Vec<i32>, usize), String> {
        let prompt_len = 1usize;
        let n_beams = self.num_beams;

        // ---- initial decoder pass over the start token (batch 1) ----
        let mut logits: Vec<Vec<f32>>;
        let mut enc_past: Vec<KvSlot>;
        let mut dec_past: Vec<KvSlot>;
        {
            let mask = ArrayD::from_shape_vec(
                IxDyn(&[1, source_length]),
                vec![1i64; source_length],
            )
            .map_err(|e| format!("first mask shape: {e}"))?;
            let ids = ArrayD::from_shape_vec(IxDyn(&[1, 1]), vec![self.start_id as i64])
                .map_err(|e| format!("first input_ids shape: {e}"))?;
            let hidden = ArrayD::from_shape_vec(
                IxDyn(&[1, source_length, 512]),
                encoder_hidden.to_vec(),
            )
            .map_err(|e| format!("first hidden shape: {e}"))?;
            let mask_cow = CowArray::from(mask);
            let ids_cow = CowArray::from(ids);
            let hidden_cow = CowArray::from(hidden);
            let mut values: Vec<Value> = Vec::new();
            for input in &self.decoder.inputs {
                let value = match input.name.as_str() {
                    "encoder_attention_mask" => Value::from_array(self.decoder.allocator(), &mask_cow),
                    "input_ids" => Value::from_array(self.decoder.allocator(), &ids_cow),
                    "encoder_hidden_states" => {
                        Value::from_array(self.decoder.allocator(), &hidden_cow)
                    }
                    other if other.starts_with("past_key_values.") => {
                        return Err(format!("unexpected past input on first pass: {other}"));
                    }
                    other => return Err(format!("unexpected decoder input {other}")),
                }
                .map_err(|e| format!("first-pass input: {e}"))?;
                values.push(value);
            }
            let outputs = self
                .decoder
                .run(values)
                .map_err(|e| format!("first decoder run: {e}"))?;
            let first_logits = read_logits(&outputs[0])?;
            // All beams start from identical first-step logits (HF tiles them).
            logits = vec![first_logits[0].clone(); n_beams];
            enc_past = Self::build_caches(&self.decoder, &outputs, n_beams, true)?;
            dec_past = Self::build_caches(&self.decoder, &outputs, n_beams, false)?;
        }

        let mut sequences: Vec<Vec<i32>> = vec![vec![self.pad_id as i32]; n_beams];
        let mut running: Vec<f64> = Vec::with_capacity(n_beams);
        running.push(0.0);
        while running.len() < n_beams {
            running.push(-1e9);
        }
        let mut finished_scores: Vec<f64> = Vec::new();
        let mut finished_seqs: Vec<Vec<i32>> = Vec::new();
        let mut cur_len = 1usize;
        let mut steps = 0usize;
        let max_length = self.config.max_length as usize;

        loop {
            let n = sequences.len();
            if cur_len > 1 {
                let last_tokens: Vec<i64> = sequences
                    .iter()
                    .map(|s| s.last().copied().unwrap_or(self.pad_id as i32) as i64)
                    .collect();
                let mask = ArrayD::from_shape_vec(
                    IxDyn(&[n, source_length]),
                    vec![1i64; n * source_length],
                )
                .map_err(|e| format!("mask shape: {e}"))?;
                let ids = ArrayD::from_shape_vec(IxDyn(&[n, 1]), last_tokens)
                    .map_err(|e| format!("input_ids shape: {e}"))?;
                let mask_cow = CowArray::from(mask);
                let ids_cow = CowArray::from(ids);
                // Pass 1: materialize every KV tensor into a stable container.
                // `Value::from_array` borrows its CowArray, so the cows must
                // already live at their final address before any Value exists
                // (pushing them afterwards would move borrowed data).
                let mut kv_cows: Vec<(String, CowArray<f32, IxDyn>)> = Vec::new();
                for input in &self.decoder_with_past.inputs {
                    if !input.name.starts_with("past_key_values.") {
                        continue;
                    }
                    let slot = enc_past
                        .iter()
                        .chain(dec_past.iter())
                        .find(|k| k.feed_name == input.name)
                        .ok_or_else(|| format!("missing KV slot for {}", input.name))?;
                    let arr = ArrayD::from_shape_vec(
                        IxDyn(&slot.shape.clone()),
                        slot.data.clone(),
                    )
                    .map_err(|e| format!("KV {} shape: {e}", slot.feed_name))?;
                    kv_cows.push((input.name.clone(), CowArray::from(arr)));
                }
                // Pass 2: build the input Values; KV entries borrow from
                // `kv_cows` (never mutated below) and the cows outlive
                // `values` by declaration order.
                let mut values: Vec<Value> = Vec::new();
                for input in &self.decoder_with_past.inputs {
                    // Every branch yields a `Value` (errors propagate as
                    // String via `?`), so the arms share one type.
                    let value = if input.name == "encoder_attention_mask" {
                        Value::from_array(self.decoder_with_past.allocator(), &mask_cow)
                            .map_err(|e| format!("with-past mask: {e}"))?
                    } else if input.name == "input_ids" {
                        Value::from_array(self.decoder_with_past.allocator(), &ids_cow)
                            .map_err(|e| format!("with-past ids: {e}"))?
                    } else if input.name.starts_with("past_key_values.") {
                        let cow = kv_cows
                            .iter()
                            .find(|(name, _)| *name == input.name)
                            .map(|(_, cow)| cow)
                            .ok_or_else(|| format!("missing KV tensor for {}", input.name))?;
                        Value::from_array(self.decoder_with_past.allocator(), cow)
                            .map_err(|e| format!("KV value: {e}"))?
                    } else {
                        return Err(format!("unexpected with-past input {}", input.name));
                    };
                    values.push(value);
                }
                let outputs = self
                    .decoder_with_past
                    .run(values)
                    .map_err(|e| format!("decoder run: {e}"))?;
                // `kv_cows` is dropped naturally at the end of this block,
                // after `run` consumed the Values that borrowed from it.
                logits = read_logits(&outputs[0])?;
                if logits.len() != n {
                    return Err(format!(
                        "decoder_with_past returned {} rows for {n} beams",
                        logits.len()
                    ));
                }
                // Decoder KV slots must all refresh; encoder KV stays static.
                let mut updated = 0usize;
                for (index, output) in outputs.iter().enumerate() {
                    if index == 0 {
                        continue;
                    }
                    let name = self
                        .decoder_with_past
                        .outputs
                        .get(index)
                        .map(|o| o.name.clone())
                        .unwrap_or_default();
                    if !name.starts_with("present.") {
                        continue;
                    }
                    let tensor = output
                        .try_extract::<f32>()
                        .map_err(|e| format!("{name}: {e}"))?;
                    let view = tensor.view();
                    let dims = view.shape().to_vec();
                    let data: Vec<f32> = view.iter().copied().collect();
                    if let Some(slot) = dec_past.iter_mut().find(|k| k.out_name == name) {
                        slot.update_from(dims, data)?;
                        updated += 1;
                    }
                }
                if updated != dec_past.len() {
                    return Err(format!(
                        "decoder_with_past returned {updated}/{} decoder KV tensors",
                        dec_past.len()
                    ));
                }
            }

            // ---- logits processors: PAD ban, no-repeat ngram ----
            for bi in 0..n {
                let row = &mut logits[bi];
                if self.pad_id < row.len() {
                    row[self.pad_id] = f32::NEG_INFINITY;
                }
                let seq = &sequences[bi];
                let ngram = self.no_repeat_ngram as usize;
                if ngram > 1 && seq.len() >= ngram {
                    let mut banned: HashSet<i32> = HashSet::new();
                    let tail_from = seq.len() - (ngram - 1);
                    let mut i = 0usize;
                    while i + ngram <= seq.len() {
                        let mut matches = true;
                        let mut t = 0usize;
                        while t < ngram - 1 {
                            if seq[i + t] != seq[tail_from + t] {
                                matches = false;
                                break;
                            }
                            t += 1;
                        }
                        if matches {
                            banned.insert(seq[i + ngram - 1]);
                        }
                        i += 1;
                    }
                    for b in banned {
                        if (b as usize) < row.len() {
                            row[b as usize] = f32::NEG_INFINITY;
                        }
                    }
                }
            }

            // ---- stable log-softmax per row (= renormalize_logits) ----
            let log_probs: Vec<Vec<f64>> = logits.iter().map(|row| log_softmax(row)).collect();

            // ---- raw top-(2 * num_beams) candidates ----
            let k = (2 * self.num_beams).min(n * self.vocab_size);
            let candidates = top_k(&log_probs, &running, k);
            let hits_stop: Vec<bool> = candidates
                .iter()
                .map(|c| c.token == self.eos_id || (cur_len + 1) >= max_length)
                .collect();

            // finalize: only the top num_beams candidates may become finished
            let finish_limit = self.num_beams.min(candidates.len());
            for j in 0..finish_limit {
                if hits_stop[j] {
                    let c = &candidates[j];
                    let gen_len = (cur_len + 1 - prompt_len).max(1) as f64;
                    finished_scores
                        .push(c.score / gen_len.powf(self.length_penalty));
                    let mut seq = sequences[c.beam].clone();
                    seq.push(c.token);
                    finished_seqs.push(seq);
                }
            }

            // Only the best num_beams finished hypotheses are relevant to the
            // stopping bound. Keeping every low-scoring completion makes the
            // bound progressively worse and can run all 160 steps for a short
            // input even when an excellent translation finished much earlier.
            retain_best_finished(&mut finished_scores, &mut finished_seqs, self.num_beams);

            // next running beams: drop stopped candidates, keep up to num_beams
            let mut keep: Vec<usize> = Vec::with_capacity(self.num_beams);
            for (j, stopped) in hits_stop.iter().enumerate() {
                if !stopped {
                    keep.push(j);
                    if keep.len() == self.num_beams {
                        break;
                    }
                }
            }
            if keep.is_empty() {
                break;
            }

            let src_beams: Vec<usize> = keep.iter().map(|&j| candidates[j].beam).collect();
            let mut new_sequences = Vec::with_capacity(keep.len());
            let mut new_running = Vec::with_capacity(keep.len());
            for &j in &keep {
                let c = &candidates[j];
                let mut seq = sequences[c.beam].clone();
                seq.push(c.token);
                new_sequences.push(seq);
                new_running.push(c.score);
            }
            for slot in enc_past.iter_mut() {
                slot.gather(&src_beams);
            }
            for slot in dec_past.iter_mut() {
                slot.gather(&src_beams);
            }
            sequences = new_sequences;
            running = new_running;
            cur_len += 1;
            steps += 1;

            // early-stopping heuristic (early_stopping=False)
            if finished_scores.len() >= self.num_beams {
                let gen_len = (cur_len - prompt_len).max(1) as f64;
                let mut best_running = f64::NEG_INFINITY;
                for &r in &running {
                    best_running = best_running.max(r / gen_len.powf(self.length_penalty));
                }
                let worst_finished = finished_scores
                    .iter()
                    .copied()
                    .fold(f64::INFINITY, f64::min);
                if best_running <= worst_finished {
                    break;
                }
            }
            if (cur_len - prompt_len) >= MAX_NEW_TOKENS as usize || cur_len >= max_length {
                break;
            }
        }

        let gen_len = (cur_len - prompt_len).max(1) as f64;
        let best: Vec<i32> = if !finished_scores.is_empty() {
            let mut best_idx = 0usize;
            for i in 1..finished_scores.len() {
                if finished_scores[i] > finished_scores[best_idx] {
                    best_idx = i;
                }
            }
            finished_seqs[best_idx].clone()
        } else {
            let mut best_idx = 0usize;
            let mut best_score = f64::NEG_INFINITY;
            for (i, &r) in running.iter().enumerate() {
                let s = r / gen_len.powf(self.length_penalty);
                if s > best_score {
                    best_score = s;
                    best_idx = i;
                }
            }
            sequences[best_idx].clone()
        };
        let out_tokens: Vec<i32> = best
            .into_iter()
            .filter(|&t| t != self.eos_id && t != self.pad_id as i32)
            .collect();
        Ok((out_tokens, steps))
    }

    /// Number of intra-op threads this engine was configured with.
    pub fn num_threads(&self) -> i32 {
        self.num_threads
    }
}


/// Install-time validation for a Marian pack: config + tokenizer cross
/// checks plus real session opens of all three graphs, mirroring the
/// previous Kotlin `validateMarian`. Returns the JSON fields pack.json
/// synthesis needs.
pub fn probe_marian(pack_dir: &Path) -> Result<String, String> {
    let config = MarianConfig::load(pack_dir)?;
    let tokenizer = MarianTokenizer::new(
        &std::fs::read(pack_dir.join("source.spm")).map_err(|e| format!("source.spm: {e}"))?,
        &std::fs::read(pack_dir.join("vocab.json")).map_err(|e| format!("vocab.json: {e}"))?,
    )?;
    if tokenizer.eos_token_id != config.eos_token_id {
        return Err("vocab.json eos id disagrees with config.json".into());
    }
    if tokenizer.unk_token_id != 1 {
        return Err("vocab.json does not map <unk> to id 1".into());
    }

    let env = Environment::builder()
        .with_name("tys-probe")
        .build()
        .map_err(|e| format!("ONNX Runtime environment: {e}"))?
        .into_arc();

    let encoder = open_session(&env, &pack_dir.join("encoder_model_int8.onnx"), 2)?;
    if !encoder.inputs.iter().any(|i| i.name == "input_ids")
        || !encoder.inputs.iter().any(|i| i.name == "attention_mask")
    {
        return Err("Encoder graph does not expose input_ids/attention_mask".into());
    }
    if encoder.outputs.is_empty() {
        return Err("Encoder graph has no outputs".into());
    }

    let decoder = open_session(&env, &pack_dir.join("decoder_model_int8.onnx"), 2)?;
    for name in ["encoder_attention_mask", "input_ids", "encoder_hidden_states"] {
        if !decoder.inputs.iter().any(|i| i.name == name) {
            return Err(format!("Decoder graph is missing input '{name}'"));
        }
    }
    if !decoder.outputs.iter().any(|o| o.name == "logits") {
        return Err("Decoder graph has no logits output".into());
    }
    if !decoder.outputs.iter().any(|o| o.name.starts_with("present.")) {
        return Err("Decoder graph has no KV outputs".into());
    }

    let with_past = open_session(&env, &pack_dir.join("decoder_with_past_model_int8.onnx"), 2)?;
    if !with_past.inputs.iter().any(|i| i.name == "encoder_attention_mask")
        || !with_past.inputs.iter().any(|i| i.name == "input_ids")
    {
        return Err("decoder_with_past graph is missing encoder_attention_mask or input_ids".into());
    }
    if !with_past
        .inputs
        .iter()
        .any(|i| i.name.starts_with("past_key_values."))
    {
        return Err("decoder_with_past graph does not accept a KV cache".into());
    }
    if !with_past.outputs.iter().any(|o| o.name == "logits") {
        return Err("decoder_with_past graph has no logits output".into());
    }
    if !with_past
        .outputs
        .iter()
        .any(|o| o.name.starts_with("present."))
    {
        return Err("decoder_with_past graph has no KV outputs".into());
    }

    Ok(serde_json::json!({
        "numBeams": config.num_beams,
        "maxLength": config.max_length,
    })
    .to_string())
}

/// Reads `[n, 1, V]` logits into n row vectors of V floats.
fn read_logits(value: &Value) -> Result<Vec<Vec<f32>>, String> {
    let tensor = value
        .try_extract::<f32>()
        .map_err(|e| format!("logits: {e}"))?;
    let view = tensor.view();
    let dims = view.shape().to_vec();
    if dims.len() != 3 || dims[1] != 1 {
        return Err(format!("Unexpected logits shape {dims:?}"));
    }
    let n = dims[0];
    let v = dims[2];
    let mut rows = Vec::with_capacity(n);
    for row in 0..n {
        // Array form: tuples only implement NdIndex for fixed dimensions,
        // while IxDyn accepts `[Ix; N]` (ndarray ndindex.rs).
        rows.push((0..v).map(|i| view[[row, 0, i]]).collect());
    }
    Ok(rows)
}

/// Keep the best completed hypotheses and their sequences in matching order.
fn retain_best_finished(scores: &mut Vec<f64>, sequences: &mut Vec<Vec<i32>>, limit: usize) {
    debug_assert_eq!(scores.len(), sequences.len());
    while scores.len() > limit {
        let worst = scores.iter().enumerate().min_by(|a, b| a.1.total_cmp(b.1))
            .map(|(index, _)| index).expect("nonempty finished hypotheses");
        scores.remove(worst);
        sequences.remove(worst);
    }
}

/// Numerically stable log-softmax with the reference's NaN-skipping max.
fn log_softmax(row: &[f32]) -> Vec<f64> {
    let mut out = vec![0f64; row.len()];
    let mut max = f64::NEG_INFINITY;
    for &v in row {
        if !v.is_nan() {
            max = max.max(v as f64);
        }
    }
    if max == f64::NEG_INFINITY {
        out.fill(f64::NEG_INFINITY);
        return out;
    }
    let mut sum = 0f64;
    for &v in row {
        sum += (v as f64 - max).exp();
    }
    let normalizer = sum.ln();
    for (i, &v) in row.iter().enumerate() {
        out[i] = v as f64 - max - normalizer;
    }
    out
}

/// Global top-k of `log_probs[beam][token] + running[beam]` via per-row
/// top-k plus a merged sort — the exact algorithm of the Kotlin `topK`.
fn top_k(log_probs: &[Vec<f64>], running: &[f64], k: usize) -> Vec<Candidate> {
    let vocab_size = log_probs.first().map(|r| r.len()).unwrap_or(0);
    let per_row = k.min(vocab_size);
    let mut merged: Vec<Candidate> = Vec::with_capacity(log_probs.len() * per_row);
    for (r, row) in log_probs.iter().enumerate() {
        let mut local: Vec<Candidate> = Vec::with_capacity(per_row + 1);
        for (v, &lp) in row.iter().enumerate() {
            let score = lp + running[r];
            if score.is_nan() {
                continue;
            }
            let cand = Candidate {
                score,
                beam: r,
                token: v as i32,
            };
            if local.len() < per_row {
                local.push(cand);
                if local.len() == per_row {
                    local.sort_by(candidate_order);
                }
            } else if candidate_order(&cand, local.last().unwrap()) == Ordering::Less {
                let last = local.len() - 1;
                local[last] = cand;
                let mut i = last;
                while i > 0 && candidate_order(&local[i], &local[i - 1]) == Ordering::Less {
                    local.swap(i, i - 1);
                    i -= 1;
                }
            }
        }
        merged.extend(local);
    }
    merged.sort_by(candidate_order);
    let limit = k.min(merged.len());
    merged.truncate(limit);
    merged
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finished_hypotheses_keep_only_best_scores_and_matching_sequences() {
        let mut scores = vec![-2.0, -0.5, -5.0, -1.0];
        let mut sequences = vec![vec![2], vec![5], vec![50], vec![10]];
        retain_best_finished(&mut scores, &mut sequences, 2);
        assert_eq!(scores, vec![-0.5, -1.0]);
        assert_eq!(sequences, vec![vec![5], vec![10]]);
    }

    #[test]
    fn log_softmax_is_stable_and_normalized() {
        let probs = log_softmax(&[1000.0f32, 1000.0, 1000.0]);
        let sum: f64 = probs.iter().map(|p| p.exp()).sum();
        assert!((sum - 1.0).abs() < 1e-9, "sum={sum}");
        // All-equal row: each log-prob is ln(1/3).
        assert!((probs[0] - (1.0f64 / 3.0).ln()).abs() < 1e-9);
    }

    #[test]
    fn log_softmax_handles_neg_infinity_rows() {
        let probs = log_softmax(&[f32::NEG_INFINITY, f32::NEG_INFINITY]);
        assert!(probs.iter().all(|&p| p == f64::NEG_INFINITY));
    }

    #[test]
    fn top_k_orders_by_score_then_beam_then_token() {
        // Two beams, three tokens each: scores are constructed so ties
        // exercise beam-before-token ordering.
        let rows = vec![
            vec![0.5f64, 0.9, 0.1],
            vec![0.9f64, 0.5, 0.1],
        ];
        let running = vec![0.0f64, 0.0];
        let out = top_k(&rows, &running, 4);
        assert_eq!(out.len(), 4);
        assert_eq!((out[0].beam, out[0].token), (0, 1));
        assert_eq!((out[1].beam, out[1].token), (1, 0));
        // Third: 0.5 tie between (0,0) and (1,1) → lower beam first.
        assert_eq!((out[2].beam, out[2].token), (0, 0));
        assert_eq!((out[3].beam, out[3].token), (1, 1));
    }

    #[test]
    fn kv_slot_tile_and_gather_follow_kotlin_semantics() {
        let mut slot = KvSlot {
            feed_name: "past_key_values.x".into(),
            out_name: "present.x".into(),
            shape: vec![1, 2, 2, 1],
            data: vec![1.0, 2.0, 3.0, 4.0],
            is_encoder: false,
        };
        slot.tile(2).unwrap();
        assert_eq!(slot.shape, vec![2, 2, 2, 1]);
        assert_eq!(slot.data, vec![1.0, 2.0, 3.0, 4.0, 1.0, 2.0, 3.0, 4.0]);
        // Identity gather is a no-op.
        slot.gather(&[0, 1]);
        assert_eq!(slot.data.len(), 8);
        // Swap rows: blocks of 4.
        slot.gather(&[1, 0]);
        assert_eq!(slot.shape, vec![2, 2, 2, 1]);
        assert_eq!(
            slot.data,
            vec![1.0, 2.0, 3.0, 4.0, 1.0, 2.0, 3.0, 4.0] // rows identical after tile
        );
    }
}
