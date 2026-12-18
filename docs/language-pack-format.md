# Language-pack release contract

The base app includes OCR/runtime code only; translation weights are separate. Do not publish test or production model files in the Android asset/source directories.

## Release layout

A GitHub Release may contain `packs-index.json` and zero or more archives. Discovery is initiated from the Packs screen. The app reads release metadata, finds the exact `packs-index.json` asset, and resolves each index `assetName` against assets on that same release. The URL and downloaded byte count come from the GitHub asset metadata, not from the index document.

`packs-index.json` is a JSON object with a `packs` array. Each entry contains:

| Field | Meaning |
| --- | --- |
| `id` | Unique lowercase ID matching `[a-z0-9][a-z0-9-]{1,63}` |
| `source`, `target` | One supported pair: `zh-en`, `en-zh`, `es-zh` |
| `version` | Human-readable model version |
| `assetName` | Exact ZIP asset filename on this release |
| `sha256` | 64-character lowercase hex SHA-256 of the complete ZIP |
| `bytes` | Exact ZIP byte length (also checked against release metadata) |

URLs in the index are not accepted. App download URLs are resolved from the GitHub Release API and restricted to HTTPS GitHub release asset hosts. SHA-256 detects archive corruption/substitution relative to the catalog; the index itself is not cryptographically signed by this app.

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

The app downloads only on an explicit user action, verifies archive SHA and length, extracts to an app-private staging directory, verifies paths, metadata and each model resource, opens the model, then renames the previous pack to a rollback directory and activates the stage. It restores the prior pack when activation fails. Removal is explicit. The partial `.part` archive is deleted on cancellation/failure; range-resume is not implemented.
