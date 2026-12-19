package com.translatescreen.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * SentencePiece + vocab.json port tests against golden fixtures captured from
 * the verified Python reference (sentencepiece 0.2.3 + transformers 4.57.6).
 * Skips when the model directory is not provided (CI passes
 * `-Dmarian.model.dir=...` after downloading the release archive).
 */
class MarianTokenizerTest {

    private val modelDir: File? = System.getProperty("marian.model.dir")
        ?.takeIf { it.isNotBlank() }
        ?.let { File(it).takeIf(File::isDirectory) }

    private fun tokenizer(): MarianTokenizer {
        assumeTrue("marian.model.dir not set or missing; skipping tokenizer test", modelDir != null)
        val dir = modelDir!!
        return MarianTokenizer(File(dir, "source.spm").readBytes(), File(dir, "vocab.json").readBytes())
    }

    private data class Fixture(
        val input: String,
        val srcIds: IntArray,
        val output: String,
        val outputIds: IntArray,
        val srcPieces: List<String>,
    )

    private fun fixtures(): List<Fixture> {
        val stream = checkNotNull(javaClass.classLoader.getResourceAsStream("marian_fixtures.json")) {
            "marian_fixtures.json is missing from test resources"
        }
        val json = org.json.JSONObject(stream.readBytes().toString(Charsets.UTF_8))
        val cases = json.getJSONArray("cases")
        return (0 until cases.length()).map { index ->
            val entry = cases.getJSONObject(index)
            Fixture(
                input = entry.getString("input"),
                srcIds = entry.getJSONArray("srcIds").let { arr -> IntArray(arr.length()) { arr.getInt(it) } },
                output = entry.getString("output"),
                outputIds = entry.getJSONArray("outputIds").let { arr -> IntArray(arr.length()) { arr.getInt(it) } },
                srcPieces = entry.getJSONArray("srcPieces").let { arr -> (0 until arr.length()).map { arr.getString(it) } },
            )
        }
    }

    @Test
    fun sourcePieceSegmentationMatchesSentencePieceReference() {
        val tokenizer = tokenizer()
        for (fixture in fixtures()) {
            assertEquals(
                "pieces for ${fixture.input}",
                fixture.srcPieces,
                tokenizer.sourcePieces(fixture.input),
            )
        }
    }

    @Test
    fun encoderIdsMatchHuggingFacePathIncludingAppendedEos() {
        val tokenizer = tokenizer()
        for (fixture in fixtures()) {
            assertArrayEquals(
                "ids for ${fixture.input}",
                fixture.srcIds,
                tokenizer.encodeSource(fixture.input),
            )
            assertEquals("eos id", 0, tokenizer.eosTokenId)
            assertEquals("last id must be the appended eos", 0, fixture.srcIds.last())
        }
    }

    @Test
    fun decodeMatchesHuggingFaceConvertTokensToString() {
        val tokenizer = tokenizer()
        for (fixture in fixtures()) {
            assertEquals(
                "decode for ${fixture.input}",
                fixture.output,
                tokenizer.decode(fixture.outputIds),
            )
        }
    }

    @Test
    fun diagnosticEncodePipeline() {
        val tokenizer = tokenizer()
        val input = "你好世界"
        val dump = "DIAG normalize=[" + tokenizer.normalize(input) + "]"
            + " sourcePieces=" + tokenizer.sourcePieces(input)
            + " encodeSource=" + tokenizer.encodeSource(input).toList()
            + " | abc normalize=[" + tokenizer.normalize("abc") + "]"
            + " pieces=" + tokenizer.sourcePieces("abc")
        org.junit.Assert.fail(dump)
    }

    @Test
    fun normalizationAddsDummyPrefixAndFoldsFullwidthForms() {
        val tokenizer = tokenizer()
        // nmt_nfkc folds fullwidth forms to ASCII and prepends the dummy prefix.
        assertTrue(tokenizer.normalize("abc").startsWith("\u2581"))
        assertEquals("abc", tokenizer.normalize("abc").removePrefix("\u2581"))
        assertEquals("ABC", tokenizer.normalize("ＡＢＣ").removePrefix("\u2581"))
    }
}
