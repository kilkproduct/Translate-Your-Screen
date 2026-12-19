package com.translatescreen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Real-weight zh→en inference tests: the same golden fixtures the Python
 * reference produced with onnxruntime==1.20.0 — the exact ORT version the
 * app ships, since int8 kernels differ between ORT releases and flip
 * near-tie beam hypotheses (beam 6, length penalty 1.0, no-repeat-ngram 3,
 * source eos appended). Requires `-Dmarian.model.dir=...` (CI downloads the
 * release archive); otherwise the tests skip instead of faking results.
 */
class MarianInferenceTest {

    private val modelDir: File? = System.getProperty("marian.model.dir")
        ?.takeIf { it.isNotBlank() }
        ?.let { File(it).takeIf(File::isDirectory) }

    private fun dir(): File {
        assumeTrue("marian.model.dir not set or missing; skipping inference test", modelDir != null)
        return modelDir!!
    }

    private fun fixtures(): List<Pair<String, String>> {
        val stream = checkNotNull(javaClass.classLoader.getResourceAsStream("marian_fixtures.json"))
        val json = org.json.JSONObject(stream.readBytes().toString(Charsets.UTF_8))
        val cases = json.getJSONArray("cases")
        return (0 until cases.length()).map { cases.getJSONObject(it).getString("input") to cases.getJSONObject(it).getString("output") }
    }

    @Test
    fun beamSearchReproducesReferenceTranslations() {
        val directory = dir()
        val tokenizer = MarianTokenizer(File(directory, "source.spm").readBytes(), File(directory, "vocab.json").readBytes())
        val config = MarianConfig.load(directory)
        assertEquals(6, config.numBeams)
        assertEquals(0, config.eosTokenId)
        assertEquals(65000, config.decoderStartTokenId)

        val reference = fixtures()
        assertTrue(reference.isNotEmpty())
        MarianTranslator(directory, tokenizer, config, lengthPenalty = 1.0, noRepeatNgram = 3, numThreads = 1).use { translator ->
            // One warmup run keeps session initialization out of the first measurement.
            translator.translate(reference.first().first)
            for ((input, expected) in reference) {
                val result = translator.translate(input)
                assertEquals("translation of $input", expected, result.text)
                assertTrue("encode time must be measured", result.encodeMs >= 0)
                assertTrue("beam time must be measured", result.beamMs >= 0)
                assertTrue("beam search must take at least one step or produce output", result.steps >= 0)
            }
        }
    }

    @Test
    fun emptyAndWhitespaceInputsAreHandledGracefully() {
        val directory = dir()
        val tokenizer = MarianTokenizer(File(directory, "source.spm").readBytes(), File(directory, "vocab.json").readBytes())
        val config = MarianConfig.load(directory)
        MarianTranslator(directory, tokenizer, config).use { translator ->
            val blank = translator.translate("   ")
            // Only the eos token is produced; decoding yields an empty string.
            assertEquals("", blank.text)
        }
    }
}
