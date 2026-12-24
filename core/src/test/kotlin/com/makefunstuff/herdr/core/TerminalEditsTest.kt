package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.terminal.Cell
import com.makefunstuff.herdr.core.terminal.TerminalEmulator
import com.makefunstuff.herdr.core.terminal.TerminalGlance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Edits that land on half of a wide character, repeats, and what the screen around a terminal follows. */
class TerminalEditsTest {
    private fun screen(text: String, cols: Int = 10, rows: Int = 2) = TerminalEmulator(cols, rows).apply { feed(text) }

    /** Every continuation cell stands right after a character two cells wide. */
    private fun assertWhole(t: TerminalEmulator) {
        for (y in 0 until t.rows) for (x in 0 until t.cols) if (t.cell(x, y).isContinuation) {
            assertTrue(x > 0 && !t.cell(x - 1, y).isContinuation && t.cell(x - 1, y).text != null, "half a character at $x,$y")
        }
    }

    @Test
    fun aWideCharacterOverTheFirstHalfOfTheNextLeavesNoHalfBehind() {
        // 界 at 0 and 面 at 2; 中 written at 1 takes the second half of one and the first of the other.
        val t = screen("界面x\u001b[1;2H中")
        assertEquals(" 中 x", t.lineText(0))
        assertFalse(t.cell(3, 0).isContinuation)
        assertWhole(t)
    }

    @Test
    fun erasingDeletingAndInsertingNeverLeaveHalfACharacter() {
        for (edit in listOf("\u001b[K", "\u001b[1K", "\u001b[X", "\u001b[2X", "\u001b[P", "\u001b[2P", "\u001b[@", "\u001b[2@", "\u001b[1J", "a", "界")) {
            for (column in 1..10) assertWhole(screen("界面中文字\u001b[1;${column}H$edit"))
        }
    }

    @Test
    fun aRepeatedEscapeStillStartsASequence() {
        assertEquals("red", screen("\u001b\u001b[31mred").lineText(0))
        assertEquals(1, screen("\u001b\u001b[31mred").cell(0, 0).fg)
    }

    @Test
    fun repPrintsTheLastCharacterAgain() {
        assertEquals("a----b", screen("a-\u001b[3bb").lineText(0))
        assertEquals("界界", screen("界\u001b[b").lineText(0))
        // With nothing printed yet there is nothing to repeat, and an absurd count ends.
        assertEquals("", screen("\u001b[5b").lineText(0))
        assertEquals("xxxxxxxxxx", screen("x\u001b[999999999b").lineText(0))
    }

    @Test
    fun clearedCellsKeepTheProgramsBackground() {
        val t = screen("\u001b[44m\u001b[2K")
        assertEquals(4, t.cell(5, 0).bg)
        assertTrue(screen("abc\u001b[2K").cell(1, 0) === Cell.BLANK)
    }

    @Test
    fun theGlanceChangesOnlyWithWhatIsShownAroundTheGrid() {
        val t = TerminalEmulator(40, 3, historyLimit = 100)
        t.feed("working 1s")
        val before = TerminalGlance.of(t)
        t.feed("\rworking 2s")
        assertEquals(before, TerminalGlance.of(t), "a frame like any other")
        assertNull(before.asks)

        t.feed("\r\n[sudo] password for dev: ")
        assertEquals("[sudo] password for dev:", TerminalGlance.of(t).asks)
        t.feed("\r\n\r\n\r\nok")
        assertNull(TerminalGlance.of(t).asks)
        t.scrollBack(2)
        assertEquals(2, TerminalGlance.of(t).scrolledBack)
        t.resize(20, 5)
        assertEquals(20 to 5, TerminalGlance.of(t).let { it.cols to it.rows })
    }
}
