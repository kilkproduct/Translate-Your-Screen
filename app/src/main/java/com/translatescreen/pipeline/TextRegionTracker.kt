package com.translatescreen.pipeline

/** Geometry retained in memory only; coordinates refer to the captured frame. */
internal data class RegionBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/** Exact-text, nearest-neighbour identity across OCR passes; not optical flow. */
internal class TextRegionTracker(private val capacity: Int = 256, private val maxDistance: Int = 160) {
    private data class Track(val id: Long, val text: String, var bounds: RegionBounds, var seen: Long)
    private val tracks = ArrayList<Track>()
    private val claimed = HashSet<Long>()
    private var nextId = 1L
    private var frame = 0L

    init { require(capacity > 0 && maxDistance > 0) }
    fun beginFrame() { frame++; claimed.clear() }

    fun identify(text: String, bounds: RegionBounds, blocked: Set<Long> = emptySet()): Long {
        val match = tracks.asSequence().filter { it.text == text && it.id !in claimed && it.id !in blocked }.map { track ->
            val dx = track.bounds.centerX.toLong() - bounds.centerX
            val dy = track.bounds.centerY.toLong() - bounds.centerY
            track to dx * dx + dy * dy
        }.filter { it.second <= maxDistance.toLong() * maxDistance }.minByOrNull { it.second }?.first
        val track = match ?: Track(nextId++, text, bounds, frame).also {
            if (tracks.size >= capacity) tracks.removeAt(tracks.indices.minByOrNull { i -> tracks[i].seen }!!)
            tracks.add(it)
        }
        track.bounds = bounds; track.seen = frame; claimed.add(track.id)
        return track.id
    }

    fun clear() { tracks.clear(); claimed.clear() }
}
