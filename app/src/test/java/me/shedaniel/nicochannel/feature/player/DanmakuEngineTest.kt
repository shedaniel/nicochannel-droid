package me.shedaniel.nicochannel.feature.player

import me.shedaniel.nicochannel.feature.player.DanmakuPosition.*
import org.junit.Assert.*
import org.junit.Test

class DanmakuEngineTest {
    private fun comment(time: Long, mode: DanmakuPosition = SCROLL, width: Int = 20) =
        DanmakuComment("$time-$mode-$width", time, "$width", 0, position = mode, colorHex = "#ffffff")

    private fun DanmakuEngine.at(time: Long, height: Float = 160f, settings: DanmakuSettings = DanmakuSettings()) =
        frame(time, 200f, height, 10f, settings) { text, _ -> text.toFloat() }

    @Test fun scrollingChecksEntryAndCatchUp() {
        val engine = DanmakuEngine(listOf(comment(0), comment(100), comment(1000, width = 180)))
        val glyphs = engine.at(1000)
        assertEquals(3, glyphs.map { it.y }.distinct().size)
        val shared = DanmakuEngine(listOf(comment(0), comment(1200)))
        for (t in 1200L..5999 step 100) {
            val (first, second) = shared.at(t, 16f)
            assertTrue(first.x + first.width + 4 <= second.x)
            assertEquals(first.y, second.y)
        }
    }

    @Test fun stacksFromBothEdgesAndDropsOverflow() {
        val engine = DanmakuEngine(listOf(comment(0, TOP), comment(1, TOP), comment(2, BOTTOM),
            comment(3, BOTTOM), comment(4)))
        val glyphs = engine.at(4, 64f)
        assertEquals(listOf(8f, 24f, 56f, 40f), glyphs.map { it.y })
        assertTrue(glyphs.all { it.x == 90f })
        assertTrue(engine.at(6004, 64f).isEmpty())
    }

    @Test fun speedOpacityScaleAndDisabled() {
        val engine = DanmakuEngine(listOf(comment(0)))
        val settings = DanmakuSettings(speed = 2f, opacity = .4f, fontScale = 1.5f)
        val glyph = engine.at(1500, settings = settings).single()
        assertEquals(90f, glyph.x, .01f)
        assertEquals(15f, glyph.textSize)
        assertEquals(.4f, glyph.opacity)
        assertTrue(engine.at(3000, settings = settings).isEmpty())
        assertTrue(engine.at(500, settings = settings.copy(enabled = false)).isEmpty())
    }

    @Test fun seekMeasuresOnlyVisibleWindowInBothDirections() {
        val engine = DanmakuEngine((10000 downTo 0).map { comment(it * 1000L) })
        for (time in listOf(9000000L, 12000L)) {
            var measured = 0
            val items = engine.frame(time, 200f, 160f, 10f, DanmakuSettings()) { _, _ -> measured++; 20f }
            assertEquals(6, measured)
            assertEquals((time - 5000..time step 1000).toList(), items.map { it.comment.playbackTimeMs })
        }
    }

    @Test fun appendWhilePausedAndLateSelfComment() {
        val engine = DanmakuEngine()
        assertTrue(engine.at(100).isEmpty())
        engine.append(comment(100))
        assertFalse(engine.at(100).single().highlighted)
        engine.append(comment(90).copy(isSelf = true, isPending = true))
        assertTrue(engine.at(100).first().highlighted)
        assertEquals(2, engine.at(101).size)
    }
}
