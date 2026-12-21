# Runtime and tokenizer selection

This document records what the model archive actually contains, which
open-source implementations were evaluated for tokenization and inference,
and why the shipped stack was chosen. Every claim about existing projects was
checked against their repositories and release artifacts, and the shipped
implementation is benchmarked on every CI run (see
[testing.md](testing.md)).

## 1. Archive inspection (`mt-zh-en.zip`)

The release archive contains eight files in a `zh-en/` directory and no
tokenizer or inference implementation, only tokenizer *model data* and ONNX
graphs:

| File | Role |
| --- | --- |
| `config.json` | `model_type: marian`, `vocab_size: 65001`, `d_model: 512`, 6 encoder/decoder layers, 8 attention heads, token ids (start 65000, eos 0, pad 65000) |
| `generation_config.json` | `num_beams: 6`, `max_length: 512`, `bad_words_ids: [[65000]]` (PAD ban) |
| `vocab.json` | Flat shared vocabulary: piece string to id, 65001 entries (`</s>` = 0, `<unk>` = 1) |
| `source.spm` | SentencePiece unigram model: 32000 pieces with Viterbi scores, `nmt_nfkc` precompiled normalizer (237538-byte trie blob) |
| `target.spm` | SentencePiece model used by the Python reference for decode verification; unused at runtime (decode goes through `vocab.json`) |
| `encoder_model_int8.onnx` | `input_ids`, `attention_mask` (int64 `[1, S]`) to `last_hidden_state` (float `[1, S, 512]`) |
| `decoder_model_int8.onnx` | First pass: `encoder_attention_mask`, `input_ids`, `encoder_hidden_states` to `logits` plus 12 `present.*` KV outputs |
| `decoder_with_past_model_int8.onnx` | Cached pass: `encoder_attention_mask`, `input_ids`, 24 `past_key_values.*` inputs (6 layers x encoder/decoder key/value) to `logits` plus 12 `present.*` outputs |

Preprocessing and postprocessing are defined by the Hugging Face
`MarianTokenizer`/`MarianForConditionalGeneration` path: nmt_nfkc
normalization, unigram Viterbi segmentation, `vocab.json` id mapping, an
appended source eos, then beam search with PAD banning, no-repeat-3-grams,
length penalty and early stopping. That behavior is implemented in the
Rust crate (`native/src/`, engine + tokenizer modules) and validated against
20 golden outputs produced by the verified Python reference
(`sentencepiece 0.2.3` + `transformers 4.57.6`).

## 2. Tokenizer options

| Option | What exists for Android | License | Decision |
| --- | --- | --- | --- |
| Google SentencePiece (upstream) | C++ only. The repository has no `java/` or `android/` directory and v0.2.x releases ship Python wheels and C++ source archives, no AAR/JAR | Apache-2.0 | Rejected as a dependency: using it would mean writing new JNI glue plus a CMake/NDK build and bundling a native library per ABI. None of that ships as a reusable artifact |
| Third-party SentencePiece wrappers | No maintained mainstream Maven artifact found in code search; apps that use SentencePiece on Android vendor their own JNI/CMake modules | mixed | Rejected: nothing maintained to depend on |
| Hugging Face `tokenizers` (Rust core) | No published Android AAR; raw `.spm` files are not accepted without converting the model to the HF JSON format on device | MIT | Rejected: adds a native library plus a conversion layer |
| MediaPipe `tasks-text` | SentencePiece support is coupled to TFLite embedder models, not usable as a standalone `.spm` tokenizer for an ONNX pipeline | Apache-2.0 | Rejected: wrong integration surface |
| Rust port in `native/` (shipped) | Direct port of the exact upstream algorithms (`darts.h`, `normalizer.cc`, `unigram_model.cc::EncodeOptimized`) plus the HF vocab mapping, compiled into the app's existing `tys_core` Rust crate (no extra ABI surface beyond the crate the app already ships) | Apache-2.0 (attribution in `licenses/NOTICE.md`) | **Chosen**: one native library the app already builds per ABI, byte-for-byte parity with the reference on all 20 golden cases, benchmarked every CI run |

The port is an adaptation of existing open-source code, not a new tokenizer
design: the trie, the precompiled normalizer and the Viterbi encoder follow
the upstream implementations line by line, and the only model-specific glue
is the `vocab.json` id mapping and the appended eos.

## 3. Inference runtime options

| Option | Fit for this model | Decision |
| --- | --- | --- |
| ONNX Runtime Android (`com.microsoft.onnxruntime:onnxruntime-android` 1.20.0) | Runs the shipped int8 graphs natively, supports dynamic KV-cache shapes, ships CPU and NNAPI execution providers in one AAR, no model conversion | **Chosen** (already the app's runtime; pack contract pins the version) |
| ONNX Runtime reduced/"mobile" build | On Android the published artifact is the same AAR; selective-build AOT only helps very large models | Not needed: three small graphs, size controlled by ABI splits and R8 |
| TensorFlow Lite / LiteRT | Requires converting Marian encoder-decoder int8 ONNX to TFLite; the ONNX-to-TF converters are archived or unmaintained for this architecture | Rejected: would be a theoretical compatibility layer with quality risk |
| CTranslate2 | Requires re-exporting the model to the CT2 format and building the library for Android ourselves; no official Android artifacts | Rejected: conversion plus custom native build for no measured gain |

## 4. Lightweight execution rules the code follows

- The three ONNX sessions are created once per installed pack and cached by
  `pack.json` fingerprint; they are reused for every translation and closed
  when the pack changes or the translator is torn down.
- Model weights are never copied into the APK or into per-request buffers;
  ONNX Runtime maps the pack files, and KV state lives in primitive
  `Vec<f32>` slots inside the Rust engine that are updated in place (grown
  only when the decoder cache length changes).
- Tokenization allocates only the output arrays for the request; the loaded
  SentencePiece trie, scores and normalizer blob are shared for the pack's
  lifetime.
- Quantized int8 graphs are used as shipped; quality is locked by the golden
  translation tests rather than assumed.
- Execution is CPU-only for both pack formats. NNAPI is not attempted: the
  per-step dynamic KV shapes force graph recompiles under NNAPI and int8
  `MatMulInteger` coverage is driver-dependent, and this repository has no
  device harness to verify per-operator provider assignment. The benchmark
  records CPU numbers only and claims no accelerator results.

## 5. Performance verification

The Rust integration suite (`native/tests/marian_golden.rs`) runs on every
CI build against the real model: tokenizer fixtures (pieces, ids, decode,
normalization), config invariants, pack probe validation, and all 20 golden
translations through the beam search (correctness assertions). The same
suite's benchmark test writes `ci-logs/marian-benchmark.json` (uploaded
with the diagnostics artifact): tokenizer load, cold/warm tokenization
latency, engine load (three sessions), cold and warm translate with
encode/beam split, process peak RSS (`VmHWM`), CPU count and architecture.
Timing is report-only so shared runners cannot make the build flaky;
correctness is asserted separately by the golden translation cases. CI
points the engine at the host `libonnxruntime.so` from the same
`onnxruntime==1.20.0` install that generates the goldens on that machine.
