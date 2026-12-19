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
        val dir = modelDir!!
        val input = "你好世界"
        val spm = SentencePieceModel(File(dir, "source.spm").readBytes())

        // Tiny known-good trie: does PieceTrie itself work in Kotlin?
        val tiny = PieceTrie.build(listOf("ab", "abc"))
        val w1 = TrieWalk(0, 0)
        val step1 = tiny.traverse(byteArrayOf('a'.code.toByte()), w1, 1)
        val step2 = tiny.traverse(byteArrayOf('b'.code.toByte()), w1, 2)
        val w2 = TrieWalk(0, 0)
        tiny.traverse(byteArrayOf('a'.code.toByte()), w2, 1)
        tiny.traverse(byteArrayOf('b'.code.toByte()), w2, 2)
        val step3 = tiny.traverse(byteArrayOf('c'.code.toByte()), w2, 3)
        val w3 = TrieWalk(0, 0)
        val stepMismatch = tiny.traverse(byteArrayOf('z'.code.toByte()), w3, 1)

        // Multibyte edge through the same table (the U+2581 prefix bytes).
        val sq = PieceTrie.build(listOf("\u2581x"))
        val w4 = TrieWalk(0, 0)
        val sq1 = sq.traverse(byteArrayOf(0xE2.toByte()), w4, 1)
        val sq2 = sq.traverse(byteArrayOf(0x96.toByte()), w4, 2)
        val sq3 = sq.traverse(byteArrayOf(0x81.toByte()), w4, 3)
        val sq4 = sq.traverse("x".toByteArray(), w4, 4)

        val dump = "DIAG normalize=[${tokenizer.normalize(input)}]" +
            " sourcePieces=${tokenizer.sourcePieces(input)}" +
            " encodeSource=${tokenizer.encodeSource(input).toList()}" +
            " | abc pieces=${tokenizer.sourcePieces("abc")}" +
            " | spmHead=${spm.pieces.take(6)} spm2554=${spm.pieces.getOrNull(2554)}" +
            " | tiny=[a:$step1 ab:$step2 abc:$step3 z:$stepMismatch]" +
            " | sq=[E2:$sq1 96:$sq2 81:$sq3 x:$sq4]"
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
