package com.translatescreen.model

import com.translatescreen.packs.MarianPack
import com.translatescreen.packs.MarianPackFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * MarianMT archive layout detection and pack.json synthesis tests using
 * synthetic archives (no model weights required).
 */
class MarianArchiveLayoutTest {

    private fun zipOf(entries: Map<String, ByteArray>): File {
        val file = File.createTempFile("tys-test", ".zip")
        file.deleteOnExit()
        ZipOutputStream(file.outputStream().buffered()).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun namesOf(file: File): List<String> =
        java.util.zip.ZipInputStream(file.inputStream().buffered()).use { input ->
            val names = mutableListOf<String>()
            while (true) {
                val entry = input.nextEntry ?: break
                names.add(entry.name)
                input.closeEntry()
            }
            names
        }

    private fun synthesizeRoundTrip(): org.json.JSONObject {
        val files = MarianPack.REQUIRED_FILES.mapIndexed { index, name ->
            MarianPackFile(name, bytes = (index + 1) * 1000L, sha256 = "%064x".format(index + 1))
        }
        val json = MarianPack.synthesize(
            id = "mt-zh-en",
            source = "zh",
            target = "en",
            version = "abc123def456",
            displayName = "MarianMT zh→en · int8 ONNX",
            files = files,
            modelBytes = files.filter { it.name in MarianPack.ONNX_FILES }.sumOf { it.bytes },
            maxWorkingSetBytes = files.filter { it.name in MarianPack.ONNX_FILES }.sumOf { it.bytes } + 192L * 1024 * 1024,
            numBeams = 6,
            maxNewTokens = 160,
            lengthPenalty = 1.0,
            noRepeatNgramSize = 3,
        )
        return json
    }

    @Test
    fun synthesizedPackJsonParsesBackWithAllInvariants() {
        val parsed = MarianPack.parse(synthesizeRoundTrip())
        assertEquals("mt-zh-en", parsed.id)
        assertEquals("zh", parsed.source)
        assertEquals("en", parsed.target)
        assertEquals(MarianPack.FORMAT, synthesizeRoundTrip().getString("format"))
        assertEquals(6, parsed.numBeams)
        assertEquals(3, parsed.noRepeatNgramSize)
        assertEquals(MarianPack.REQUIRED_FILES.toSet(), parsed.files.map { it.name }.toSet())
        assertTrue(parsed.maxWorkingSetBytes >= parsed.modelBytes)
    }

    @Test
    fun packJsonWithWrongFormatIsRejected() {
        val json = synthesizeRoundTrip().put("format", "tys-causal-wordpiece-onnx-v1")
        val failure = runCatching { MarianPack.parse(json) }.exceptionOrNull()
        assertTrue("expected rejection, got success", failure is IllegalArgumentException)
    }

    @Test
    fun packJsonWithMissingFileIsRejected() {
        val json = synthesizeRoundTrip()
        val files = json.getJSONArray("files")
        json.put("files", org.json.JSONArray().put(files.getJSONObject(0)))
        val failure = runCatching { MarianPack.parse(json) }.exceptionOrNull()
        assertTrue("expected rejection for incomplete file list", failure is IllegalArgumentException)
    }

    @Test
    fun modelBytesMustMatchOnnxGraphSizes() {
        val json = synthesizeRoundTrip().put("modelBytes", 12345)
        val failure = runCatching { MarianPack.parse(json) }.exceptionOrNull()
        assertTrue("expected rejection for wrong modelBytes", failure is IllegalArgumentException)
    }

    @Test
    fun marianDirectoryLayoutHasRecognizableEntries() {
        val entries = linkedMapOf<String, ByteArray>()
        for (name in MarianPack.REQUIRED_FILES) entries["zh-en/$name"] = ByteArray(16)
        val names = namesOf(zipOf(entries))
        assertTrue(names.contains("zh-en/config.json"))
        assertEquals(1, names.count { it.endsWith("/config.json") })
        assertTrue(names.none { it == "pack.json" })
    }

    @Test
    fun archiveEntryNamesAreRejectedWhenUnsafe() {
        val unsafe = listOf("../escape.json", "/absolute.json", "a\\b.json")
        for (name in unsafe) {
            val file = zipOf(linkedMapOf(name to ByteArray(4)))
            val rejected = runCatching {
                java.util.zip.ZipInputStream(file.inputStream().buffered()).use { input ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        require(
                            entry.name.length <= 200 && !entry.name.startsWith("/") &&
                                !entry.name.contains('\\') && !entry.name.contains("..")
                        ) { "unsafe" }
                        input.closeEntry()
                    }
                }
            }.isFailure
            assertTrue("entry $name must be rejected", rejected)
            file.delete()
        }
    }
}
