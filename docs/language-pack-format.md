# Language-pack release contract

The base app includes OCR/runtime code only; translation weights are separate. Do not publish test or production model files in the Android asset/source directories.

Two installation formats are supported: the legacy three-file catalog pack (`tys-causal-wordpiece-onnx-v1`, below) and MarianMT model archives (`tys-marian-mt-v1`, imported from storage through the Packs screen).

## Release layout

A GitHub Release may contain `packs-index.json` and zero or more archives. Discovery is initiated from the Packs screen. The app reads release metadata, finds the exact `packs-index.json` asset, and resolves each index `assetName` against assets on that same release. The URL and downloaded byte count come from the GitHub asset metadata, not from the index document.

`packs-index.json` is a JSON object with a `packs` array. Each entry contains:

| Field | Meaning |
| --- | --- |
| `id` | Unique lowercase ID matching `[a-z0-9][a-z0-9-]{1,63}` |
| `source`, `target` | One supported pair: `zh-en`, `en-zh`, `es-zh` |
| `version` | Model version: human-readable for legacy packs; for Marian packs the 12-hex content version `MarianPack.deriveVersion()` synthesizes (SHA-256 over the sorted per-file ASCII digests), so catalog installs pass the metadata-match check |
| `assetName` | Exact ZIP asset filename on this release |
| `sha256` | 64-character lowercase hex SHA-256 of the complete ZIP |
| `bytes` | Exact ZIP byte length (also checked against release metadata) |

URLs in the index are not accepted. App download URLs are resolved from the GitHub Release API and restricted to HTTPS GitHub release asset hosts. SHA-256 detects archive corruption/substitution relative to the catalog; the index itself is not cryptographically signed by this app.

### Publishing

`.github/workflows/publish-language-pack.yml` builds the index from the reference archive and publishes (or refreshes) the `language-packs-v1` release:

1. Trigger with `git tag packs-v1 && git push origin packs-v1` (or run the workflow manually).
2. The runner downloads the model archive from its canonical URL and checks the SHA-256 pinned in the workflow.
3. `scripts/build-pack-index.py` verifies the archive contains exactly the eight required files under the pair directory, then writes `packs-index.json` with the per-file digests, the derived content `version`, and the ZIP digest/size.
4. The workflow creates (or refreshes, `--clobber`) a non-draft, non-prerelease release carrying `packs-index.json` plus the ZIP, and asserts both assets are present.

The index `version` is produced by the same algorithm as `MarianPack.deriveVersion()`; `MarianPackVersionTest` pins the shared test vector on the JVM side, and the workflow announces the built index as a `::notice` annotation for verification.

## Archive contents

A ZIP contains exactly three regular files at its root; paths, directories, duplicates and additional files are rejected:

- `pack.json`
- `model.onnx`
- `vocab.txt`

The archive has a declared compressed size at most 2 GiB and expanded files are limited to 2 GiB and 20× declared archive bytes. A model is capped at 512 MiB, vocabulary at 64 MiB, and `maxWorkingSetBytes` must declare a value from the model-file size through 768 MiB. These are pack admission ceilings/declarations, not a proof or runtime-enforced peak-RAM limit; validate candidate packs on devices. Model and vocabulary are checked for exact declared sizes and SHA-256. The ONNX model must open successfully before installation is activated.

### `pack.json`

Required fields:

```json
{
  "format": "tys-causal-wordpiece-onnx-v1",
  "id": "zh-en-example",
  "source": "zh",
  "target": "en",
  "version": "1.0.0",
  "modelSha256": "64 lowercase hexadecimal characters",
  "vocabSha256": "64 lowercase hexadecimal characters",
  "modelBytes": 1,
  "vocabBytes": 1,
  "maxWorkingSetBytes": 1,
  "directionToken": "<2en>",
  "bosTokenId": 0,
  "eosTokenId": 1,
  "unknownTokenId": 2,
  "maxNewTokens": 128,
  "runtime": {"name": "onnxruntime-android", "minVersion": "1.20.0"},
  "minAndroidApi": 26,
  "supportedAbis": ["arm64-v8a", "x86_64"],
  "dependencies": [],
  "inputIdsName": "input_ids",
  "attentionMaskName": "attention_mask",
  "outputLogitsName": "logits"
}
```

The size/hash values above describe the schema only; they are not a valid model fixture or a publishable pack.

## ONNX graph and tokenizer semantics

This is an intentionally narrow model contract, not a general-purpose model hub:

- `input_ids`: int64 `[1, sequence]` token IDs.
- `attention_mask`: int64 `[1, sequence]`, ones for the supplied prefix.
- The input sequence is `[BOS, direction-token, WordPiece(source text)..., generated IDs...]`.
- The model is a causal decoder that consumes the full prefix at every step and returns logits for the full prefix. Output is float `[1, sequence, vocabulary]` or `[1, vocabulary]`; the runtime selects the last sequence position, argmaxes, and repeats until EOS or the declared limit.
- `vocab.txt` maps token ID to the line's zero-based index. IDs are unique. Text is NFKC-normalized and lowercased; basic punctuation/CJK splitting and greedy WordPiece splitting are performed in the app.
- The direction token and special IDs must correspond to the model's training/export contract. The graph must not require additional inputs, hidden-state caches, dynamic provider-specific inputs or custom tokenizer operators.

This full-prefix greedy method can be slow for large vocabularies and sequences, and WordPiece may be unsuitable for many multilingual translation models. No representative model weights or output-quality test have been published. A candidate pack must be tested on actual Chinese→English, English→Chinese and Spanish→Chinese sentences, and measured for model initialization, decode quality, memory and latency before release.

## Install/update/removal

The app downloads only on an explicit user action, verifies archive SHA and length, extracts to an app-private staging directory, verifies paths, metadata and each model resource, opens the model, then renames the previous pack to a rollback directory and activates the stage. It restores the prior pack when activation fails. Removal is explicit. Interrupted downloads retain a resumable `.part` cache (subject to 14-day cleanup); invalid sizes or SHA-256 failures remove the partial file.

## MarianMT model archives (`tys-marian-mt-v1`)

MarianMT zh/en/es models install from **Import archive** on the Packs screen (Storage Access Framework; the file picker reads only the document the user chooses) or from the GitHub release catalog (`install()` runs the same layout detection, extraction, digest and metadata checks as import). The expected archive is the published `mt-zh-en.zip`-style release zip (SHA-256 `5fed6e1ccf29058586f73b8e7345ebc41acc447310ae207a27a25b38894997c2` for the reference model).

### Archive layout

The ZIP contains exactly the eight model files, either at the archive root or inside a single top-level directory named after the pair (`zh-en/`, `en-zh/`, `es-zh/`):

- `config.json`
- `generation_config.json`
- `vocab.json`
- `source.spm`
- `target.spm`
- `encoder_model_int8.onnx`
- `decoder_model_int8.onnx`
- `decoder_with_past_model_int8.onnx`

Missing, duplicate or extra entries are rejected. Entry names must be relative and free of `..`, backslashes or leading slashes; the archive is capped at 2 GiB and the expanded tree at min(2 GiB, 20x archive bytes). When the files sit at the root, the language pair comes from the picked file name (`mt-<source>-<target>.zip`).

### Synthesized `pack.json`

The archive does not carry `pack.json`; the importer synthesizes it after validation:

| Field | Value |
| --- | --- |
| `format` | `tys-marian-mt-v1` |
| `id` | `mt-<source>-<target>` |
| `version` | First 12 hex characters of the SHA-256 over the sorted per-file SHA-256 digests |
| `displayName` | `MarianMT <source> to <target> - int8 ONNX` |
| `files[]` | All eight files with exact `bytes` and `sha256` |
| `modelBytes` | Sum of the three ONNX graph sizes |
| `maxWorkingSetBytes` | `modelBytes + 192 MiB` |
| `generation` | `numBeams` 6, `maxNewTokens` min(160, `maxLength - 1`), `lengthPenalty` 1.0, `noRepeatNgramSize` 3 |
| `runtime` | `onnxruntime-android` `minVersion` `1.20.0` |
| `minAndroidApi` / `supportedAbis` / `dependencies` | 26 / `arm64-v8a`, `x86_64` / empty |

### Validation performed before activation

1. Layout detection and entry-name safety checks while streaming the copy.
2. Exact file-set match, per-file size and streaming SHA-256 recomputation.
3. `config.json` and `source.spm`/`vocab.json` really parse: eos id agreement between config and vocab, `<unk>` at id 1.
4. All three ONNX graphs open in ONNX Runtime and expose the required inputs/outputs (`input_ids`/`attention_mask` on the encoder; `encoder_attention_mask`, `input_ids`, `encoder_hidden_states`, `logits` and `present.*` on the first decoder pass; `encoder_hidden_states`, `past_key_values.*` and `logits` on the cached pass).
5. Device API and ABI compatibility, then atomic activation with a rollback backup (same as catalog packs).

### Runtime contract

Input text is SentencePiece-normalized (nmt_nfkc), encoded with `source.spm` and appended with eos id 0; ids are mapped through the flat 65001-entry `vocab.json`. Decoding runs beam search exactly like the verified reference: six beams, length penalty 1.0 over `score / gen_len`, no-repeat 3-grams over generated ids, PAD masked to negative infinity, global top-12 raw candidates per step, finished beams kept by normalized score with an early stop, caps of 160 generated tokens (512 sequence length), and EOS/PAD filtered from output. `target.spm` is not used at runtime.

The legacy three-file catalog path is unchanged; MarianMT archives are import-only.
