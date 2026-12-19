package com.translatescreen.model

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.system.measureNanoTime

/**
 * Measures the real MarianMT stack on the CI host and writes a JSON report.
 *
 * Phases (all against the real model files, no fixtures-substituted weights):
 *   1. tokenizer load (SentencePiece model + vocab parse)
 *   2. cold and warm tokenization latency
 *   3. translator load (three ONNX sessions)
 *   4. cold translate, then warm-session translate with encode/beam/decode split
 *   5. peak JVM heap and process peak RSS (VmHWM), plus ONNX Runtime
 *      provider availability (accelerated providers attempted, CPU fallback)
 *
 * The test is report-only: timing assertions would be flaky on shared CI
 * runners. Correctness is asserted separately by [MarianInferenceTest].
 * Output path comes from `-Dmarian.benchmark.output=...`; without it the
 * report is only printed to the test log.
 */
class MarianBenchmarkTest {

    private val modelDir: File? = System.getProperty("marian.model.dir")
        ?.takeIf { it.isNotBlank() }
        ?.let { File(it).takeIf(File::isDirectory) }

    private data class Stat(val name: String, val values: List<Double>, val unit: String) {
        val min: Double get() = values.min()
        val max: Double get() = values.max()
        val avg: Double get() = values.average()
        val median: Double get() = values.sorted()[values.size / 2]
    }

    @Test
    fun benchmarkTokenizerAndInference() {
        assumeTrue("marian.model.dir not set or missing; skipping benchmark", modelDir != null)
        val dir = modelDir!!
        val report = LinkedHashMap<String, Any>()

        // ---- 1. tokenizer load ----
        lateinit var tokenizer: MarianTokenizer
        val tokenizerLoadMs = measureMs { tokenizer = MarianTokenizer(File(dir, "source.spm").readBytes(), File(dir, "vocab.json").readBytes()) }
        report["tokenizerLoadMs"] = tokenizerLoadMs

        // ---- 2. tokenization latency (cold first call, then warm) ----
        val samples = loadFixtures()
        val inputs = samples.map { it.first }
        val coldEncodeMs = measureMs { tokenizer.encodeSource(inputs.first()) }
        report["tokenizeColdFirstMs"] = coldEncodeMs
        val encodeTimes = ArrayList<Double>(500)
        val decodeTimes = ArrayList<Double>(500)
        repeat(500) { i ->
            val input = inputs[i % inputs.size]
            val ids = tokenizer.encodeSource(input)
            encodeTimes += measureMs { tokenizer.encodeSource(input) }.toDouble()
            // Decode the golden output ids so the measured work is realistic.
            val outputIds = samples[i % samples.size].second
            decodeTimes += measureMs { tokenizer.decode(outputIds) }.toDouble()
            require(ids.isNotEmpty())
        }
        report["tokenizeWarmAvgMs"] = round3(encodeTimes.average())
        report["tokenizeWarmMedianMs"] = round3(encodeTimes.sorted()[encodeTimes.size / 2])
        report["tokenizeWarmP95Ms"] = round3(percentile(encodeTimes, 0.95))
        report["decodeWarmAvgMs"] = round3(decodeTimes.average())
        report["decodeWarmMedianMs"] = round3(decodeTimes.sorted()[decodeTimes.size / 2])

        // ---- 3. translator load (three ONNX sessions) ----
        val config = MarianConfig.load(dir)
        lateinit var translator: MarianTranslator
        val translatorLoadMs = measureMs {
            translator = MarianTranslator(dir, tokenizer, config, lengthPenalty = 1.0, noRepeatNgram = 3)
        }
        report["translatorLoadMs"] = translatorLoadMs

        try {
            // ---- 4. cold translate, then warm-session translates ----
            val coldStart = System.nanoTime()
            val cold = translator.translate(inputs.first())
            val coldTotalMs = (System.nanoTime() - coldStart) / 1_000_000.0
            report["translateColdFirstMs"] = round3(coldTotalMs)
            require(cold.text.isNotBlank() || cold.outputTokens == 0)

            val totals = ArrayList<Double>(10)
            val encodes = ArrayList<Double>(10)
            val beams = ArrayList<Double>(10)
            val steps = ArrayList<Int>(10)
            repeat(10) { i ->
                val start = System.nanoTime()
                val result = translator.translate(inputs[i % inputs.size])
                totals += (System.nanoTime() - start) / 1_000_000.0
                encodes += result.encodeMs.toDouble()
                beams += result.beamMs.toDouble()
                steps += result.steps
            }
            report["translateWarmAvgMs"] = round3(totals.average())
            report["translateWarmMedianMs"] = round3(totals.sorted()[totals.size / 2])
            report["translateWarmMinMs"] = round3(totals.min())
            report["translateWarmMaxMs"] = round3(totals.max())
            report["translateWarmEncodeAvgMs"] = round3(encodes.average())
            report["translateWarmBeamAvgMs"] = round3(beams.average())
            report["translateWarmBeamStepsAvg"] = round3(steps.average())

            // ---- memory: JVM heap and process peak RSS ----
            val runtime = Runtime.getRuntime()
            System.gc()
            val heapBeforeKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024
            translator.translate(inputs.first())
            val heapAfterKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024
            report["heapUsedBeforeKb"] = heapBeforeKb
            report["heapUsedAfterTranslateKb"] = heapAfterKb
            report["processPeakRssKb"] = readVmHwmKb()

            // ---- 5. providers / accelerated backend availability ----
            report["ortAvailableProviders"] = ortProviders()
            report["nnapiAttempt"] = tryNnapi(dir)
            report["cpuCores"] = Runtime.getRuntime().availableProcessors()
            report["osArch"] = System.getProperty("os.arch") ?: "unknown"
        } finally {
            translator.close()
        }

        val json = buildString {
            append("{\n")
            val entries = report.entries.toList()
            entries.forEachIndexed { index, (key, value) ->
                val rendered = when (value) {
                    is String -> "\"${value.replace("\"", "\\\"")}\""
                    is List<*> -> value.joinToString(prefix = "[", postfix = "]") { element ->
                        "\"${element.toString().replace("\"", "\\\"")}\""
                    }
                    else -> value.toString()
                }
                append("  \"$key\": $rendered")
                if (index != entries.lastIndex) append(',')
                append('\n')
            }
            append("}\n")
        }
        println("---- MarianMT benchmark ----")
        report.forEach { (key, value) -> println(String.format(Locale.ROOT, "%-32s %s", key, value)) }
        println("----------------------------")
        val outputPath = System.getProperty("marian.benchmark.output")
        if (!outputPath.isNullOrBlank()) {
            val out = File(outputPath)
            out.parentFile?.mkdirs()
            out.writeText(json)
            println("benchmark report written to ${out.absolutePath}")
        }
    }

    private fun loadFixtures(): List<Pair<String, IntArray>> {
        val stream = checkNotNull(javaClass.classLoader.getResourceAsStream("marian_fixtures.json"))
        val json = org.json.JSONObject(stream.readBytes().toString(Charsets.UTF_8))
        val cases = json.getJSONArray("cases")
        return (0 until cases.length()).map { index ->
            val entry = cases.getJSONObject(index)
            entry.getString("input") to entry.getJSONArray("outputIds").let { arr -> IntArray(arr.length()) { arr.getInt(it) } }
        }
    }

    private fun measureMs(block: () -> Unit): Long {
        val nanos = measureNanoTime(block)
        return nanos / 1_000_000
    }

    private fun percentile(values: List<Double>, p: Double): Double {
        val sorted = values.sorted()
        val index = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    private fun round3(value: Double): Double = Math.round(value * 1000.0) / 1000.0

    private fun readVmHwmKb(): Long = runCatching {
        File("/proc/self/status").readLines()
            .firstOrNull { it.startsWith("VmHWM:") }
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.getOrNull(1)
            ?.toLongOrNull()
            ?: -1L
    }.getOrDefault(-1L)

    private fun ortProviders(): List<String> = runCatching {
        val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
        val get = env.javaClass.getMethod("getProviders")
        (get.invoke(env) as List<*>).mapNotNull { provider ->
            (provider as? Enum<*>)?.name ?: provider?.toString()
        }
    }.getOrDefault(emptyList())

    /**
     * Attempts an NNAPI session on this host. Desktop JVMs have no NNAPI
     * runtime, so the recorded failure text is the honest result; device
     * verification lives in the device acceptance matrix.
     */
    private fun tryNnapi(dir: File): String {
        val options = ai.onnxruntime.OrtSession.SessionOptions()
        return try {
            options.addNnapi()
            ai.onnxruntime.OrtEnvironment.getEnvironment()
                .createSession(File(dir, "encoder_model_int8.onnx").absolutePath, options)
                .use { "NNAPI session created on this host" }
        } catch (failure: Throwable) {
            "unavailable: ${(failure.message ?: failure.javaClass.simpleName).take(160)}"
        } finally {
            runCatching { options.close() }
        }
    }
}
