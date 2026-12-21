package com.translatescreen.pipeline

import org.junit.Assert.*
import org.junit.Test

class ChineseTextFilterTest {
    @Test fun acceptsHanAndRejectsLatinOnlyAndMixedElements() {
        assertTrue(ChineseTextFilter.isHanOnlyUnit("你好！"))
        assertTrue(ChineseTextFilter.isHanOnlyUnit("𠀀"))
        assertFalse(ChineseTextFilter.isHanOnlyUnit("Menu"))
        assertFalse(ChineseTextFilter.isHanOnlyUnit("文A"))
        assertFalse(ChineseTextFilter.isHanOnlyUnit("123"))
    }
}
