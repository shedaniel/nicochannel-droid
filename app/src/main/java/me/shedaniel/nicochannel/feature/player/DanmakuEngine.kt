package me.shedaniel.nicochannel.feature.player

import kotlin.math.ceil

/** Coordinates are in pixels. The caller supplies the same font metrics used to draw. */
class DanmakuEngine(comments: List<DanmakuComment> = emptyList()) {
    data class Glyph(
        val comment: DanmakuComment, val x: Float, val y: Float, val width: Float,
        val textSize: Float, val opacity: Float, val highlighted: Boolean,
    )

    private data class Layout(val width: Float, val height: Float, val font: Float, val duration: Long)
    private data class Occupant(val comment: DanmakuComment, val width: Float)
    private val timeline = comments.sortedBy { it.playbackTimeMs }.toMutableList()
    private var layout: Layout? = null
    private var previous = -1L
    private var cursor = 0
    private var lanes = arrayOfNulls<Occupant>(0)

    private fun lowerBound(time: Long): Int {
        var lo = 0
        var hi = timeline.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (timeline[mid].playbackTimeMs < time) lo = mid + 1 else hi = mid
        }
        return lo
    }

    fun append(comment: DanmakuComment) {
        val index = if (timeline.isEmpty() || timeline.last().playbackTimeMs <= comment.playbackTimeMs)
            timeline.size else lowerBound(comment.playbackTimeMs)
        timeline.add(index, comment)
        if (index < cursor) layout = null
    }

    fun frame(
        timeMs: Long, width: Float, height: Float, baseFontPx: Float,
        settings: DanmakuSettings, measure: (String, Float) -> Float,
    ): List<Glyph> {
        if (!settings.enabled || width <= 0 || height <= 0) return emptyList()
        val font = (baseFontPx * settings.fontScale).coerceAtLeast(1f)
        val pitch = ceil(font * 1.24f)
        val duration = (4000 / settings.speed.coerceAtLeast(.1f)).toLong().coerceAtLeast(1)
        val pinned = (3000 / settings.speed.coerceAtLeast(.1f)).toLong().coerceAtLeast(1)
        fun lifetime(comment: DanmakuComment) =
            if (comment.position == DanmakuPosition.SCROLL) duration else pinned
        val next = Layout(width, height, font, duration)
        if (layout != next || timeMs < previous || timeMs - previous >= duration) {
            active.clear()
            lanes = arrayOfNulls((height / pitch).toInt())
            cursor = lowerBound(timeMs - duration + 1)
            layout = next
        }
        previous = timeMs
        while (cursor < timeline.size && timeline[cursor].playbackTimeMs <= timeMs) {
            val c = timeline[cursor++]
            val w = measure(c.message, font)
            val indices = if (c.position == DanmakuPosition.BOTTOM) lanes.indices.reversed() else lanes.indices
            // With linear motion the minimum gap occurs at entry or at the leader's exit.
            // Retain only the newest occupant. A missing lane drops the excess comment.
            val lane = indices.firstOrNull { i ->
                val leader = lanes[i] ?: return@firstOrNull true
                val age = c.playbackTimeMs - leader.comment.playbackTimeMs
                if (age >= lifetime(leader.comment)) return@firstOrNull true
                if (c.position != DanmakuPosition.SCROLL ||
                    leader.comment.position != DanmakuPosition.SCROLL) return@firstOrNull false
                val fraction = age.toFloat() / duration
                (width + leader.width) * fraction >= leader.width + font * .4f &&
                    (width + w) * fraction >= w + font * .4f
            } ?: continue
            val occupant = Occupant(c, w)
            lanes[lane] = occupant
            active.add(lane to occupant)
        }
        return buildList {
            val iterator = active.iterator()
            while (iterator.hasNext()) {
                val (lane, item) = iterator.next()
                val c = item.comment
                val age = timeMs - c.playbackTimeMs
                if (age >= lifetime(c)) {
                    iterator.remove()
                    continue
                }
                val x = if (c.position == DanmakuPosition.SCROLL)
                    width - (width + item.width) * (age.toFloat() / duration)
                else (width - item.width) / 2
                add(Glyph(c, x, lane * pitch + pitch / 2, item.width, font,
                    settings.opacity.coerceIn(0f, 1f), c.isSelf))
            }
        }
    }

    private val active = mutableListOf<Pair<Int, Occupant>>()
}
