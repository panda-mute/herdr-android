package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.terminal.DrawnRows
import com.makefunstuff.herdr.core.terminal.TerminalEmulator
import com.makefunstuff.herdr.core.terminal.TerminalPace
import com.makefunstuff.herdr.core.terminal.TerminalPainter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DrawnRowsTest {
    private val painter = TerminalPainter()
    private val drawn = DrawnRows()

    private fun shown(emu: TerminalEmulator, window: TerminalPainter.Window? = null) = painter.shown(emu, 10f, 20f, window)

    /** Draws as the view does; the rows that had to be drawn anew. */
    private fun draw(emu: TerminalEmulator, window: TerminalPainter.Window? = null): List<Int> {
        val s = shown(emu, window)
        drawn.begin(emu, s)
        return (s.firstRow until s.endRow).filter { drawn.take(emu, it, s) }
    }

    private fun screen() = TerminalEmulator(20, 6).apply { feed((1..6).joinToString("") { "\u001b[$it;1Hline $it" }) }

    @Test
    fun onlyRowsThatChangedAreDrawnAgain() {
        val emu = screen()
        assertEquals((0..5).toList(), draw(emu))
        assertTrue(drawn.upToDate(emu, shown(emu)))
        assertEquals(emptyList(), draw(emu))

        emu.feed("\u001b[3;1HLINE\u001b[6;7H")
        assertFalse(drawn.upToDate(emu, shown(emu)))
        assertEquals(listOf(2), draw(emu))
        // Colour alone counts too.
        emu.feed("\u001b[5;1H\u001b[31mline 5\u001b[0m\u001b[6;7H")
        assertEquals(listOf(4), draw(emu))
    }

    @Test
    fun aFullRepaintWithTheSameTextDrawsNothing() {
        val emu = screen()
        draw(emu)
        emu.feed("\u001b[2J" + (1..6).joinToString("") { "\u001b[$it;1Hline $it" })
        assertTrue(drawn.upToDate(emu, shown(emu)))
    }

    @Test
    fun theCursorAndAMarkAreDrawnWithoutTheirRows() {
        val emu = screen()
        draw(emu)
        emu.feed("\u001b[2;2H")
        assertFalse(drawn.upToDate(emu, shown(emu)))
        assertEquals(emptyList(), draw(emu))
        emu.feed("\u001b[?25l")
        assertFalse(drawn.upToDate(emu, shown(emu)))
        draw(emu)
        emu.mark = TerminalEmulator.Mark(1, 0, 3)
        assertFalse(drawn.upToDate(emu, shown(emu)))
        assertEquals(emptyList(), draw(emu))
        assertTrue(drawn.upToDate(emu, shown(emu)))
    }

    @Test
    fun whatHappensOutOfSightDrawsNothing() {
        val emu = TerminalEmulator(100, 200)
        val window = TerminalPainter.Window(0f, 0f, 100f, 200f)
        draw(emu, window)
        emu.feed("\u001b[150;1Hbelow\u001b[3;80Hbeside\u001b[180;1H")
        // The cursor went from the top to far below: that is seen once.
        assertEquals(emptyList(), draw(emu, window))
        emu.feed("\u001b[151;1Hbelow\u001b[180;1H")
        assertTrue(drawn.upToDate(emu, shown(emu, window)))
        // At the edge: half of a wide character counts.
        emu.feed("\u001b[4;13H\u4f60\u001b[180;1H")
        assertEquals(listOf(3), draw(emu, window))
    }

    @Test
    fun rowsMovePlacesAsTheWindowDoes() {
        val emu = TerminalEmulator(20, 300).apply { for (y in 1..300) feed("\u001b[$y;1H$y") }
        fun at(y: Int) = TerminalPainter.Window(0f, y * 20f, 200f, y * 20f + 200f)
        draw(emu, at(50))
        // One row on: the rest are still there.
        assertEquals(listOf(62), draw(emu, at(51)))
        val s = shown(emu, at(51))
        assertEquals(s.endRow - s.firstRow, (s.firstRow until s.endRow).map(drawn::place).distinct().size)
        // Far away and back, each is its own again.
        assertEquals(13, draw(emu, at(200)).size)
        // Four places are spare: what they hold wasn't pushed out.
        assertEquals(13 - 4, draw(emu, at(51)).size)
        assertTrue(drawn.upToDate(emu, s))
        drawn.clear()
        assertFalse(drawn.upToDate(emu, s))
        assertEquals(13, draw(emu, at(51)).size)
    }

    @Test
    fun aResizeAndAnEmptyViewAreFine() {
        val emu = screen()
        draw(emu)
        emu.resize(30, 12)
        assertEquals((0..11).toList(), draw(emu))
        assertFalse(DrawnRows().upToDate(emu, shown(emu)))
    }

    @Test
    fun framesComeSlowlyUnlessSomeoneUsesTheTerminal() {
        val pace = TerminalPace()
        assertEquals(TerminalPace.WATCHING_MS, pace.pause(5))
        pace.used(1_000)
        assertEquals(0, pace.pause(1_000))
        assertEquals(0, pace.pause(1_000 + TerminalPace.IN_USE_MS - 1))
        assertEquals(TerminalPace.WATCHING_MS, pace.pause(1_000 + TerminalPace.IN_USE_MS))
    }
}
