package com.translatescreen.model

import com.translatescreen.packs.MarianPack
import com.translatescreen.packs.MarianPackFile
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the pack content-version algorithm shared with the release publisher
 * (`scripts/build-pack-index.py`): both sides must produce the same value or
 * catalog installs fail the "Pack metadata does not match the catalog" check.
 */
class MarianPackVersionTest {

    @Test
    fun deriveVersionMatchesThePublishPipelineVector() {
        val files = MarianPack.REQUIRED_FILES.mapIndexed { index, name ->
            MarianPackFile(name, bytes = (index + 1) * 1000L, sha256 = "%064x".format(index + 1))
        }
        // Expected value computed by scripts/build-pack-index.py over the same
        // vector (sorted-by-name ASCII digests, SHA-256, first 12 hex chars).
        assertEquals("e6394b617637", MarianPack.deriveVersion(files))
    }

    @Test
    fun deriveVersionIsOrderIndependentThroughNameSorting() {
        val a = MarianPack.REQUIRED_FILES.mapIndexed { i, n -> MarianPackFile(n, 1L, "%064x".format(i + 1)) }
        assertEquals(MarianPack.deriveVersion(a), MarianPack.deriveVersion(a.reversed()))
    }
}
