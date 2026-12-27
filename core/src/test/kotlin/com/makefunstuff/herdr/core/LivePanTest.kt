package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.terminal.LivePan
import com.makefunstuff.herdr.core.terminal.TerminalEmulator
import kotlin.test.Test
import kotlin.test.assertEquals

/** Rows 10 px tall with 4 px around the grid. */
class LivePanTest {
    private fun top(emu: TerminalEmulator, height: Int) = synchronized(emu.lock) { LivePan.top(emu, 10f, height.toFloat(), 4f) }

    private fun full() = TerminalEmulator(20, 50).apply { feed((1..50).joinToString("\r\n") { "line $it" }) }

    @Test
    fun aGridThatFitsStaysAtItsTop() = assertEquals(0f, top(full(), 508))

    @Test
    fun theKeyboardLeavesTheLastLineAtTheBottom() {
        assertEquals(508f - 300, top(full(), 300))
        assertEquals(508f - 200, top(full(), 200))
    }

    @Test
    fun blankRowsUnderThePromptDoNotCount() {
        val shell = TerminalEmulator(20, 50).apply { feed("one\r\ntwo\r\n$ ") }
        assertEquals(0f, top(shell, 200))
        // 30 lines in use of 50: the 30th at the bottom, not the 50th.
        val half = TerminalEmulator(20, 50).apply { feed((1..30).joinToString("\r\n") { "line $it" }) }
        assertEquals(308f - 200, top(half, 200))
    }

    @Test
    fun linesUnderTheCursorShowWhileItDoesToo() {
        // An agent's box with its status under the cursor: the status shows.
        assertEquals(508f - 200, top(full().apply { feed("\u001b[47;3H") }, 200))
        // An editor's cursor near the top of a full screen: its line first.
        assertEquals(50f, top(full().apply { feed("\u001b[6;1H") }, 200))
        // Hidden, it is wherever the program left it.
        assertEquals(508f - 200, top(full().apply { feed("\u001b[6;1H\u001b[?25l") }, 200))
    }

    @Test
    fun aColouredRowIsInUse() {
        val bar = TerminalEmulator(20, 50).apply { feed("\u001b[50;1H\u001b[44m\u001b[2K\u001b[0m\u001b[48;1H") }
        assertEquals(508f - 200, top(bar, 200))
    }
}
