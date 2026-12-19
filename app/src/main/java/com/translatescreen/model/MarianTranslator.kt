package com.translatescreen.model

/*
 * Decoding semantics ported from Hugging Face transformers 4.57
 * (https://github.com/huggingface/transformers), Apache License 2.0,
 * Copyright 2022 The HuggingFace Team. See licenses/NOTICE.md.
 */

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** One translation result with measured (not estimated) timings. */
internal data class MarianTranslation(
    val text: String,
    val encodeMs: Long,
    val beamMs: Long,
    val steps: Int,
    val sourceTokens: Int,
    val outputTokens: Int,
)

/**
 * MarianMT int8 ONNX translator — a Kotlin port of the verified Python
 * reference (`hf_beam.py`), which mirrors transformers 4.57 `_beam_search`
 * at batch 1 with these exact semantics:
 *
 *  - the encoder runs once per sentence; the source input carries the
 *    appended eos token (`build_inputs_with_special_tokens`);
 *  - `decoder_model_int8` runs once on the start token; its encoder/decoder
 *    KV caches are tiled to `num_beams` rows;
 *  - `decoder_with_past_model_int8` steps the beams, gathering both KV
 *    caches by source-beam index every step (encoder KV stays static);
 *  - logits get PAD banned (bad_words_ids), no-repeat-ngram bans, then a
 *    numerically stable log-softmax (= renormalize_logits);
 *  - candidates are the raw top-(2*num_beams); the first `num_beams` may
 *    finish (score / gen_len^length_penalty), stopped candidates are removed
 *    from the running set;
 *  - search stops when the best normalized running score can no longer beat
 *    the worst finished hypothesis (early_stopping=False heuristic), or on
 *    the product safety cap / max_length.
 *
 * All session inputs/outputs use the graph's declared names; there is no
 * assumed compatibility with the legacy causal-wordpiece adapter.
 */
internal class MarianTranslator(
    packDir: File,
    private val tokenizer: MarianTokenizer,
    private val config: MarianConfig,
    private val lengthPenalty: Double = LENGTH_PENALTY_DEFAULT,
    private val noRepeatNgram: Int = NO_REPEAT_NGRAM_DEFAULT,
    numThreads: Int = 2,
) : AutoCloseable {

    private val env = OrtEnvironment.getEnvironment()
    private val encoder: OrtSession
    private val decoder: OrtSession
    private val decoderWithPast: OrtSession
    private val numBeams = config.numBeams
    private val padId = config.padTokenId
    private val eosId = config.eosTokenId
    private val startId = config.decoderStartTokenId
    private val vocabSize = config.vocabSize

    init {
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(numThreads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        try {
            encoder = env.createSession(File(packDir, "encoder_model_int8.onnx").absolutePath, options)
            decoder = env.createSession(File(packDir, "decoder_model_int8.onnx").absolutePath, options)
            decoderWithPast = env.createSession(File(packDir, "decoder_with_past_model_int8.onnx").absolutePath, options)
        } finally {
            options.close()
        }
        require(decoderWithPast.inputNames.any { it.startsWith("past_key_values.") }) {
            "decoder_with_past graph has no past_key_values inputs"
        }
    }

    /**
     * Translates one source sentence. Safe to call from any thread; CPU
     * inference means callers should stay off the main thread.
     */
    @Synchronized
    fun translate(text: String): MarianTranslation {
        val encodeStart = System.nanoTime()
        val sourceIds = tokenizer.encodeSource(text)
        if (sourceIds.size <= 1) {
            // Nothing but the appended EOS: blank input must translate to blank.
            return MarianTranslation("", 0, 0, 0, 0, 0)
        }
        val sourceLength = sourceIds.size
        val mask = LongArray(sourceLength) { 1L }
        val encoderHidden = runEncoder(sourceIds, mask)
        val encodeMs = (System.nanoTime() - encodeStart) / 1_000_000

        val beamStart = System.nanoTime()
        val result = beamSearch(sourceLength, mask, encoderHidden)
        val beamMs = (System.nanoTime() - beamStart) / 1_000_000
        return MarianTranslation(
            text = tokenizer.decode(result.tokens),
            encodeMs = encodeMs,
            beamMs = beamMs,
            steps = result.steps,
            sourceTokens = sourceLength,
            outputTokens = result.size,
        )
    }

    private class BeamOutcome(val tokens: IntArray, val steps: Int) {
        val size: Int get() = tokens.size
    }

    private fun runEncoder(sourceIds: IntArray, mask: LongArray): FloatArray {
        val shape = longArrayOf(1, sourceIds.size.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(sourceIds.size) { sourceIds[it].toLong() }), shape).use { inputIds ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape).use { attentionMask ->
                encoder.run(mapOf("input_ids" to inputIds, "attention_mask" to attentionMask)).use { result ->
                    val tensor = result[0] as OnnxTensor
                    val dims = tensor.info.shape // [1, S, 512]
                    require(dims.size == 3 && dims[0] == 1L) { "Unexpected encoder output shape ${dims.contentToString()}" }
                    val total = (dims[1] * dims[2]).toInt()
                    val out = FloatArray(total)
                    tensor.floatBuffer.rewind()
                    tensor.floatBuffer.get(out)
                    return out
                }
            }
        }
    }

    /** One named KV cache slot with row-major [beams, heads, len, dim] storage. */
    private inner class KVSlot(val name: String, shape: LongArray, data: FloatArray) {
        var shape: LongArray = shape
        var data: FloatArray = data
        val blockSize: Int get() = (shape[1] * shape[2] * shape[3]).toInt()

        fun tile(beams: Int) {
            if (shape[0] == beams.toLong()) return
            val block = blockSize
            require(shape[0] == 1L) { "Cannot tile KV cache from ${shape[0]} rows to $beams" }
            val tiled = FloatArray(block * beams)
            for (b in 0 until beams) data.copyInto(tiled, b * block, 0, block)
            data = tiled
            shape = longArrayOf(beams.toLong(), shape[1], shape[2], shape[3])
        }

        fun gather(srcBeams: IntArray) {
            if (contentEqualsOrder(srcBeams)) return
            val block = blockSize
            val out = FloatArray(block * srcBeams.size)
            for (i in srcBeams.indices) {
                data.copyInto(out, i * block, srcBeams[i] * block, (srcBeams[i] + 1) * block)
            }
            data = out
            shape = longArrayOf(srcBeams.size.toLong(), shape[1], shape[2], shape[3])
        }

        private fun contentEqualsOrder(srcBeams: IntArray): Boolean {
            if (srcBeams.size != shape[0].toInt()) return false
            for (i in srcBeams.indices) if (srcBeams[i] != i) return false
            return true
        }

        fun toTensor(): OnnxTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

        fun updateFrom(tensor: OnnxTensor) {
            val dims = tensor.info.shape
            require(dims.size == 4) { "Unexpected KV shape ${dims.contentToString()}" }
            val total = (dims[0] * dims[1] * dims[2] * dims[3]).toInt()
            if (data.size != total) data = FloatArray(total)
            tensor.floatBuffer.rewind()
            tensor.floatBuffer.get(data)
            shape = dims
        }
    }

    /** Builds per-name KV caches from the first decoder pass. */
    private fun buildCaches(
        presentNames: List<String>,
        outputs: OrtSession.Result,
        beams: Int,
        encoderKind: Boolean,
    ): List<KVSlot> {
        val slots = ArrayList<KVSlot>(presentNames.size)
        for (name in presentNames) {
            val isEncoder = name.contains(".encoder.")
            if (isEncoder != encoderKind) continue
            // Result.get(String) returns Optional<OnnxValue>; unwrap before the cast.
            val tensor = outputs.get(name).orElse(null) as? OnnxTensor ?: continue
            val dims = tensor.info.shape
            val block = (dims[1] * dims[2] * dims[3]).toInt()
            val data = FloatArray(block) // batch row 0, then tiled
            tensor.floatBuffer.rewind()
            tensor.floatBuffer.get(data)
            val slot = KVSlot(
                name.replace("present.", "past_key_values."),
                longArrayOf(1L, dims[1], dims[2], dims[3]),
                data,
            )
            slot.tile(beams)
            slots.add(slot)
        }
        require(slots.isNotEmpty()) { "No ${if (encoderKind) "encoder" else "decoder"} KV outputs in first decoder pass" }
        return slots
    }

    private fun beamSearch(sourceLength: Int, mask: LongArray, encoderHidden: FloatArray): BeamOutcome {
        val promptLen = 1

        // ---- initial decoder pass over the start token (batch 1) ----
        var logits: Array<FloatArray> = emptyArray()
        var encPast: List<KVSlot> = emptyList()
        var decPast: List<KVSlot> = emptyList()
        val firstInputs = mapOf(
            "encoder_attention_mask" to OnnxTensor.createTensor(env, LongBuffer.wrap(mask), longArrayOf(1, sourceLength.toLong())),
            "input_ids" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(startId.toLong())), longArrayOf(1, 1)),
            "encoder_hidden_states" to OnnxTensor.createTensor(env, FloatBuffer.wrap(encoderHidden), longArrayOf(1, sourceLength.toLong(), 512)),
        )
        try {
            decoder.run(firstInputs).use { out ->
                val firstLogits = readLogits(out[0] as OnnxTensor)
                // All beams start from identical first-step logits (HF tiles them).
                logits = Array(numBeams) { firstLogits[0].copyOf() }
                val present = decoder.outputNames.filter { it.startsWith("present.") }.sorted()
                encPast = buildCaches(present, out, numBeams, encoderKind = true)
                decPast = buildCaches(present, out, numBeams, encoderKind = false)
            }
        } finally {
            firstInputs.values.forEach { it.close() }
        }

        var sequences = Array(numBeams) { intArrayOf(padId) }
        var running = DoubleArray(numBeams) { if (it == 0) 0.0 else -1e9 }
        val finishedScores = ArrayList<Double>()
        val finishedSeqs = ArrayList<IntArray>()
        var curLen = 1
        var steps = 0

        while (true) {
            val n = sequences.size
            if (curLen > 1) {
                val lastTokens = LongArray(n) { sequences[it][sequences[it].size - 1].toLong() }
                val feed = HashMap<String, OnnxTensor>(4 + encPast.size + decPast.size)
                feed["encoder_attention_mask"] = OnnxTensor.createTensor(
                    env, LongBuffer.wrap(LongArray(n * sourceLength) { 1L }), longArrayOf(n.toLong(), sourceLength.toLong())
                )
                feed["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(lastTokens), longArrayOf(n.toLong(), 1))
                for (slot in encPast) feed[slot.name] = slot.toTensor()
                for (slot in decPast) feed[slot.name] = slot.toTensor()
                try {
                    decoderWithPast.run(feed).use { out ->
                        logits = readLogits(out[0] as OnnxTensor)
                        var updated = 0
                        for (slot in decPast) {
                            val tensor = out.get(slot.name.replace("past_key_values.", "present.")).orElse(null) as? OnnxTensor
                            if (tensor != null) { slot.updateFrom(tensor); updated++ }
                        }
                        require(updated == decPast.size) {
                            "decoder_with_past returned $updated/${decPast.size} decoder KV tensors; outputs=${decoderWithPast.outputNames}"
                        }
                    }
                } finally {
                    feed.values.forEach { it.close() }
                }
            }

            // ---- logits processors: bad words (PAD), no-repeat ngram ----
            for (bi in 0 until n) {
                val row = logits[bi]
                row[padId] = Float.NEGATIVE_INFINITY
                val seq = sequences[bi]
                if (noRepeatNgram > 1 && seq.size >= noRepeatNgram) {
                    val banned = HashSet<Int>()
                    val tailFrom = seq.size - (noRepeatNgram - 1)
                    var i = 0
                    while (i + noRepeatNgram <= seq.size) {
                        var matches = true
                        var t = 0
                        while (t < noRepeatNgram - 1) {
                            if (seq[i + t] != seq[tailFrom + t]) { matches = false; break }
                            t++
                        }
                        if (matches) banned.add(seq[i + noRepeatNgram - 1])
                        i++
                    }
                    for (b in banned) row[b] = Float.NEGATIVE_INFINITY
                }
            }

            // ---- stable log-softmax per row (= renormalize_logits) ----
            val logProbs = Array(n) { logSoftmax(logits[it]) }

            // ---- raw top-(2 * num_beams) candidates ----
            val k = minOf(2 * numBeams, n * vocabSize)
            val candidates = topK(logProbs, running, k)
            val hitsStop = BooleanArray(candidates.size) {
                candidates[it].token == eosId || (curLen + 1) >= config.maxLength
            }

            // finalize: only the top num_beams candidates may become finished
            val finishLimit = minOf(numBeams, candidates.size)
            for (j in 0 until finishLimit) {
                if (hitsStop[j]) {
                    val c = candidates[j]
                    val genLen = (curLen + 1 - promptLen).coerceAtLeast(1).toDouble()
                    finishedScores.add(c.score / Math.pow(genLen, lengthPenalty))
                    finishedSeqs.add(sequences[c.beam] + c.token)
                }
            }

            // next running beams: drop stopped candidates, keep up to num_beams
            val keep = ArrayList<Int>(numBeams)
            for (j in candidates.indices) {
                if (!hitsStop[j]) {
                    keep.add(j)
                    if (keep.size == numBeams) break
                }
            }
            if (keep.isEmpty()) break

            val srcBeams = IntArray(keep.size) { candidates[keep[it]].beam }
            val newSeq = Array(keep.size) { j -> sequences[candidates[keep[j]].beam] + candidates[keep[j]].token }
            val newRunning = DoubleArray(keep.size) { j -> candidates[keep[j]].score }
            for (slot in encPast) slot.gather(srcBeams)
            for (slot in decPast) slot.gather(srcBeams)
            sequences = newSeq
            running = newRunning
            curLen++
            steps++

            // early-stopping heuristic (early_stopping=False)
            if (finishedScores.isNotEmpty()) {
                val genLen = (curLen - promptLen).coerceAtLeast(1).toDouble()
                var bestRunning = Double.NEGATIVE_INFINITY
                for (i in running.indices) bestRunning = maxOf(bestRunning, running[i] / Math.pow(genLen, lengthPenalty))
                val worstFinished = finishedScores.min()
                if (bestRunning <= worstFinished) break
            }
            if ((curLen - promptLen) >= MAX_NEW_TOKENS || curLen >= config.maxLength) break
        }

        val genLen = (curLen - promptLen).coerceAtLeast(1).toDouble()
        val best: IntArray = if (finishedScores.isNotEmpty()) {
            var bestIdx = 0
            for (i in 1 until finishedScores.size) if (finishedScores[i] > finishedScores[bestIdx]) bestIdx = i
            finishedSeqs[bestIdx]
        } else {
            var bestIdx = 0
            var bestScore = Double.NEGATIVE_INFINITY
            for (i in running.indices) {
                val s = running[i] / Math.pow(genLen, lengthPenalty)
                if (s > bestScore) { bestScore = s; bestIdx = i }
            }
            sequences[bestIdx]
        }
        val outTokens = best.filter { it != eosId && it != padId }.toIntArray()
        return BeamOutcome(outTokens, steps)
    }

    // ---------------------------------------------------------------------
    // Tensor helpers
    // ---------------------------------------------------------------------

    /** Reads [n, 1, V] logits into n row arrays of V floats. */
    private fun readLogits(tensor: OnnxTensor): Array<FloatArray> {
        val dims = tensor.info.shape
        require(dims.size == 3 && dims[1] == 1L) { "Unexpected logits shape ${dims.contentToString()}" }
        val n = dims[0].toInt()
        val v = dims[2].toInt()
        val buffer = tensor.floatBuffer
        buffer.rewind()
        return Array(n) { row ->
            val out = FloatArray(v)
            buffer.get(out)
            out
        }
    }

    private fun logSoftmax(row: FloatArray): DoubleArray {
        val out = DoubleArray(row.size)
        var max = Double.NEGATIVE_INFINITY
        for (v in row) if (!v.isNaN()) max = maxOf(max, v.toDouble())
        if (max == Double.NEGATIVE_INFINITY) {
            out.fill(Double.NEGATIVE_INFINITY)
            return out
        }
        var sum = 0.0
        for (v in row) sum += Math.exp(v.toDouble() - max)
        val normalizer = Math.log(sum)
        for (i in row.indices) out[i] = row[i].toDouble() - max - normalizer
        return out
    }

    private class Candidate(val score: Double, val beam: Int, val token: Int)

    /**
     * Global top-k of `logProbs[beam][token] + running[beam]`, sorted by raw
     * score descending (ties: lower beam, then lower token — deterministic).
     * Any global top-k member lies inside its own row's top-k, so per-row
     * selection followed by a merge is exact.
     */
    private fun topK(logProbs: Array<DoubleArray>, running: DoubleArray, k: Int): List<Candidate> {
        val perRow = minOf(k, vocabSize)
        val merged = ArrayList<Candidate>(logProbs.size * perRow)
        for (r in logProbs.indices) {
            val row = logProbs[r]
            val local = ArrayList<Candidate>(perRow + 1)
            for (v in row.indices) {
                val score = row[v] + running[r]
                if (score.isNaN()) continue
                if (local.size < perRow) {
                    local.add(Candidate(score, r, v))
                    if (local.size == perRow) {
                        local.sortWith(CANDIDATE_ORDER)
                    }
                } else if (CANDIDATE_ORDER.compare(Candidate(score, r, v), local.last()) < 0) {
                    local[local.size - 1] = Candidate(score, r, v)
                    var i = local.size - 1
                    while (i > 0 && CANDIDATE_ORDER.compare(local[i], local[i - 1]) < 0) {
                        val tmp = local[i]; local[i] = local[i - 1]; local[i - 1] = tmp
                        i--
                    }
                }
            }
            merged.addAll(local)
        }
        merged.sortWith(CANDIDATE_ORDER)
        return merged.subList(0, minOf(k, merged.size))
    }

    override fun close() {
        runCatching { encoder.close() }
        runCatching { decoder.close() }
        runCatching { decoderWithPast.close() }
    }

    private companion object {
        const val LENGTH_PENALTY_DEFAULT = 1.0
        const val NO_REPEAT_NGRAM_DEFAULT = 3
        const val MAX_NEW_TOKENS = 160
        val CANDIDATE_ORDER = Comparator<Candidate> { a, b ->
            val byScore = b.score.compareTo(a.score)
            if (byScore != 0) byScore else {
                val byBeam = a.beam.compareTo(b.beam)
                if (byBeam != 0) byBeam else a.token.compareTo(b.token)
            }
        }
    }
}
