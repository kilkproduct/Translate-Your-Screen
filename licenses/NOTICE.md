# Third-party notices

This project reuses or ports code from the following upstream works. The full
Apache License 2.0 text is in [`sentencepiece-Apache-2.0.txt`](sentencepiece-Apache-2.0.txt).

| Upstream | License | Where it appears in this project |
| --- | --- | --- |
| [google/sentencepiece](https://github.com/google/sentencepiece) (Copyright 2017 Google Inc.) | Apache-2.0 | Kotlin ports of `darts_clone/darts.h`, `normalizer.cc` and `unigram_model.cc` in `app/src/main/java/com/translatescreen/model/` (`DartsTrie.kt`, `SentencePieceNormalizer.kt`, `SentencePieceModel.kt`) |
| [huggingface/transformers](https://github.com/huggingface/transformers) (Copyright 2022 The HuggingFace Team, Apache-2.0, same license text as above) | Apache-2.0 | Beam-search decoding semantics in `app/src/main/java/com/translatescreen/model/MarianTranslator.kt` (mirrors `transformers` 4.57 encoder-decoder beam search at batch 1) |
| [onnxruntime](https://github.com/microsoft/onnxruntime) | MIT | Used as a Maven dependency only (`com.microsoft.onnxruntime:onnxruntime-android`); no source copied |
