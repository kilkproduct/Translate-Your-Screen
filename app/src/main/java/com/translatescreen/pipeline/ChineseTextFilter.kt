package com.translatescreen.pipeline

/** Han-bearing spans, in Unicode code-point coordinates for approximate OCR box splitting. */
internal object ChineseTextFilter {
    data class Span(val text: String, val start: Int, val end: Int, val total: Int)

    fun spans(text: String): List<Span> {
        val points = text.codePoints().toArray()
        if (points.none { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }) return emptyList()
        if (points.none { Character.UnicodeScript.of(it) == Character.UnicodeScript.LATIN && Character.isLetter(it) }) {
            return listOf(Span(text, 0, points.size, points.size))
        }
        val result = mutableListOf<Span>()
        var start = -1
        for (i in 0..points.size) {
            val han = i < points.size && Character.UnicodeScript.of(points[i]) == Character.UnicodeScript.HAN
            if (han && start < 0) start = i
            if (!han && start >= 0) {
                result.add(Span(String(points, start, i - start), start, i, points.size))
                start = -1
            }
        }
        return result
    }
}
