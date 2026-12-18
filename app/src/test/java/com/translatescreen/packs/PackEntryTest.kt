package com.translatescreen.packs

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PackEntryTest {
    @Test fun acceptsRequiredChineseEnglishReleaseEntry() {
        val entry = PackEntry.parse(valid())
        assertEquals("zh-en-basic", entry.id)
        assertEquals("zh", entry.source)
        assertEquals(1024L, entry.bytes)
    }

    @Test fun rejectsUnapprovedDownloadSchemes() {
        assertThrows(IllegalArgumentException::class.java) {
            PackEntry.parse(valid().put("url", "http://github.com/packs/model.zip"))
        }
    }

    @Test fun rejectsHostSuffixSpoofing() {
        assertThrows(IllegalArgumentException::class.java) {
            PackEntry.parse(valid().put("url", "https://github.com.attacker.invalid/packs/model.zip"))
        }
    }

    @Test fun rejectsUnsupportedPairs() {
        assertThrows(IllegalArgumentException::class.java) {
            PackEntry.parse(valid().put("source", "es").put("target", "en"))
        }
    }

    @Test fun rejectsOversizedArchives() {
        assertThrows(IllegalArgumentException::class.java) {
            PackEntry.parse(valid().put("bytes", 3L * 1024 * 1024 * 1024))
        }
    }

    @Test fun rejectsArchivePathTraversalNames() {
        assertThrows(IllegalArgumentException::class.java) {
            PackEntry.parse(valid().put("assetName", "../pack.zip"))
        }
    }

    @Test fun rejectsUnexpectedReleaseServerPorts() {
        assertThrows(IllegalArgumentException::class.java) {
            PackEntry.parse(valid().put("url", "https://github.com:8443/model.zip"))
        }
    }

    private fun valid() = JSONObject().apply {
        put("id", "zh-en-basic"); put("source", "zh"); put("target", "en"); put("version", "1.0.0")
        put("assetName", "zh-en-basic.zip"); put("sha256", "a".repeat(64)); put("bytes", 1024)
        put("url", "https://github.com/kilkproduct/Translate-Your-Screen/releases/download/packs/zh-en-basic.zip")
    }
}
