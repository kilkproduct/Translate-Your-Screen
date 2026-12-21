package com.translatescreen.pipeline

/** Accept Han-bearing OCR elements only when they contain no Latin letters. */
internal object ChineseTextFilter {
    fun isHanOnlyUnit(text: String): Boolean {
        var han = false
        val iterator = text.codePoints().iterator()
        while (iterator.hasNext()) {
            val cp = iterator.nextInt()
            val script = Character.UnicodeScript.of(cp)
            if (script == Character.UnicodeScript.HAN) han = true
            if (script == Character.UnicodeScript.LATIN && Character.isLetter(cp)) return false
        }
        return han
    }
}
