#!/usr/bin/env python3
"""Regenerate marian_fixtures.json from the real mt-zh-en model.

The reference must run on the SAME ONNX Runtime version the app ships
(onnxruntime 1.20.0): int8 GEMM kernels differ between ORT releases at the
margin, which flips near-tie beam-search hypotheses and makes goldens
environment-dependent. This script refuses to run on any other version.

Usage:
    python scripts/generate-fixtures.py <model_dir> <existing_fixtures.json>
"""
import json
import sys

import numpy as np
import onnxruntime as ort
import sentencepiece as spm

REQUIRED_ORT = "1.20.0"
NUM_BEAMS, PAD, EOS = 6, 65000, 0
MAX_LENGTH, MAX_NEW_SAFETY, PROMPT_LEN = 512, 160, 1
LENGTH_PENALTY, NO_REPEAT = 1.0, 3


def encode_source(vocab, sp, text):
    return [vocab.get(p, 1) for p in sp.encode(text, out_type=str)] + [EOS]


def beam_search(enc, dec, dec_p, dec_outs, decp_outs, ids):
    mask = np.ones((1, len(ids)), dtype=np.int64)
    enc_out = enc.run(None, {"input_ids": np.array([ids], dtype=np.int64), "attention_mask": mask})[0]
    outs = dec.run(None, {
        "encoder_attention_mask": mask,
        "input_ids": np.array([[PAD]], dtype=np.int64),
        "encoder_hidden_states": enc_out,
    })
    logits = np.repeat(outs[0][0, -1, :].astype(np.float64)[None, :], NUM_BEAMS, axis=0)
    enc_past = {
        n.replace("present.", "past_key_values."): np.repeat(v, NUM_BEAMS, axis=0)
        for n, v in zip(dec_outs[1:], outs[1:]) if ".encoder." in n
    }
    dec_past = {
        n.replace("present.", "past_key_values."): np.repeat(v, NUM_BEAMS, axis=0)
        for n, v in zip(dec_outs[1:], outs[1:]) if ".decoder." in n
    }
    sequences = [[PAD]] * NUM_BEAMS
    running = np.array([0.0] + [-1e9] * (NUM_BEAMS - 1))
    finished = []
    cur_len = 1
    steps = 0
    while True:
        n = len(sequences)
        if cur_len > 1:
            in_ids = np.array([[seq[-1]] for seq in sequences], dtype=np.int64)
            feed = {"encoder_attention_mask": np.repeat(mask, n, axis=0), "input_ids": in_ids}
            feed.update(enc_past)
            feed.update(dec_past)
            outs = dec_p.run(None, feed)
            logits = outs[0][:, -1, :].astype(np.float64)
            pnames = [x.replace("present.", "past_key_values.") for x in decp_outs[1:]]
            for oi, name in enumerate(pnames):
                if ".decoder." in name:
                    dec_past[name] = outs[oi + 1]
        logits = logits.copy()
        logits[:, PAD] = -np.inf
        for bi, seq in enumerate(sequences):
            if len(seq) < NO_REPEAT:
                continue
            banned = set()
            tail = tuple(seq[-(NO_REPEAT - 1):])
            for i in range(len(seq) - NO_REPEAT + 1):
                ng = tuple(seq[i:i + NO_REPEAT])
                if ng[:-1] == tail:
                    banned.add(ng[-1])
            for b in banned:
                logits[bi, b] = -np.inf
        mx = logits.max(axis=-1, keepdims=True)
        log_probs = logits - mx - np.log(np.exp(logits - mx).sum(axis=-1, keepdims=True))
        cand = log_probs + running[:, None]
        flat = cand.reshape(-1)
        k = min(2 * NUM_BEAMS, flat.size)
        top_idx = np.argsort(-flat)[:k]
        top_score = flat[top_idx]
        top_beam = top_idx // logits.shape[1]
        top_tok = top_idx % logits.shape[1]
        hits_stop = (top_tok == EOS) | ((cur_len + 1) >= MAX_LENGTH)
        for j in range(min(NUM_BEAMS, k)):
            if hits_stop[j]:
                penalized = top_score[j] / ((cur_len + 1 - PROMPT_LEN) ** LENGTH_PENALTY)
                finished.append((penalized, sequences[top_beam[j]] + [int(top_tok[j])]))
        run_scores = np.where(hits_stop, top_score - 1e9, top_score)
        keep = [j for j in np.argsort(-run_scores) if not hits_stop[j]][:NUM_BEAMS]
        if not keep:
            break
        src_beams = [int(top_beam[j]) for j in keep]
        sequences = [sequences[b] + [int(top_tok[j])] for b, j in zip(src_beams, keep)]
        running = np.array([run_scores[j] for j in keep])
        enc_past = {kk: v[src_beams] for kk, v in enc_past.items()}
        dec_past = {kk: v[src_beams] for kk, v in dec_past.items()}
        cur_len += 1
        steps += 1
        if finished:
            gen_len = max(cur_len - PROMPT_LEN, 1)
            if running.max() / (gen_len ** LENGTH_PENALTY) <= min(s for s, _ in finished):
                break
        if (cur_len - PROMPT_LEN) >= MAX_NEW_SAFETY or cur_len >= MAX_LENGTH:
            break
    if finished:
        best = max(finished, key=lambda c: c[0])
    else:
        gen_len = max(cur_len - PROMPT_LEN, 1)
        best = max(
            ((s / (gen_len ** LENGTH_PENALTY), seq) for s, seq in zip(running, sequences)),
            key=lambda c: c[0],
        )
    out_ids = [t for t in best[1] if t != EOS and t != PAD]
    return out_ids, steps


def main():
    if ort.__version__ != REQUIRED_ORT:
        sys.exit(f"REFUSING to generate goldens with onnxruntime {ort.__version__}; "
                 f"the app ships {REQUIRED_ORT}. Install onnxruntime=={REQUIRED_ORT}.")
    model_dir, fixtures_path = sys.argv[1], sys.argv[2]
    existing = json.load(open(fixtures_path))
    inputs = [c["input"] for c in existing["cases"]]

    vocab = json.load(open(f"{model_dir}/vocab.json"))
    inv = {i: t for t, i in vocab.items()}
    src_sp = spm.SentencePieceProcessor(model_file=f"{model_dir}/source.spm")
    tgt_sp = spm.SentencePieceProcessor(model_file=f"{model_dir}/target.spm")

    so = ort.SessionOptions()
    so.intra_op_num_threads = 1  # matches MarianInferenceTest numThreads = 1
    enc = ort.InferenceSession(f"{model_dir}/encoder_model_int8.onnx", so, providers=["CPUExecutionProvider"])
    dec = ort.InferenceSession(f"{model_dir}/decoder_model_int8.onnx", so, providers=["CPUExecutionProvider"])
    dec_p = ort.InferenceSession(f"{model_dir}/decoder_with_past_model_int8.onnx", so, providers=["CPUExecutionProvider"])
    dec_outs = [o.name for o in dec.get_outputs()]
    decp_outs = [o.name for o in dec_p.get_outputs()]

    cases = []
    for text in inputs:
        ids = encode_source(vocab, src_sp, text)
        src_pieces = src_sp.encode(text, out_type=str)
        out_ids, steps = beam_search(enc, dec, dec_p, dec_outs, decp_outs, ids)
        out_pieces = [inv.get(i, "<unk>") for i in out_ids]
        output = tgt_sp.decode(out_pieces)
        cases.append({
            "input": text,
            "srcPieces": src_pieces,
            "srcIds": ids,
            "output": output,
            "outputIds": out_ids,
            "outputPieces": out_pieces,
            "steps": steps,
        })
        print(f"OK {text[:18]!r} -> {output!r}")

    payload = {
        "config": {
            "beams": NUM_BEAMS,
            "lengthPenalty": LENGTH_PENALTY,
            "noRepeatNgramSize": NO_REPEAT,
            "appendSourceEos": True,
            "referenceOrt": REQUIRED_ORT,
        },
        "cases": cases,
    }
    with open(fixtures_path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=1)
        fh.write("\n")
    print(f"wrote {len(cases)} cases to {fixtures_path} (onnxruntime=={REQUIRED_ORT})")


if __name__ == "__main__":
    main()
