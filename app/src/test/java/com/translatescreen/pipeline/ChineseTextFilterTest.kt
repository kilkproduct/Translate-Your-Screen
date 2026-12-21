package com.translatescreen.pipeline

import org.junit.Assert.*
import org.junit.Test

class ChineseTextFilterTest {
    @Test fun keepsHanAndIgnoresEnglishOnly() {
        assertEquals(listOf("你好！"), ChineseTextFilter.spans("你好！").map { it.text })
        assertEquals(listOf("𠀀"), ChineseTextFilter.spans("𠀀").map { it.text })
        assertTrue(ChineseTextFilter.spans("Menu").isEmpty())
        assertTrue(ChineseTextFilter.spans("123").isEmpty())
    }
    @Test fun extractsHanFromMixedElementsWithCodePointOffsets() {
        val spans = ChineseTextFilter.spans("A你好B𠀀C")
        assertEquals(listOf("你好", "𠀀"), spans.map { it.text })
        assertEquals(listOf(1, 4), spans.map { it.start })
        assertEquals(listOf(3, 5), spans.map { it.end })
        assertTrue(spans.all { it.total == 6 })
    }
}
