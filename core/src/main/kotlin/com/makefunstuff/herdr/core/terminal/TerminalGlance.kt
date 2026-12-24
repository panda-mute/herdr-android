package com.makefunstuff.herdr.core.terminal

import com.makefunstuff.herdr.core.chat.PasswordPrompt

/**
 * What the screen around a terminal shows of it. A busy agent redraws many times a second and nearly
 * always leaves all of this as it was, so the screen follows this and only the grid is drawn again
 * for each frame.
 */
data class TerminalGlance(
    val cols: Int = 0,
    val rows: Int = 0,
    /** How far back the view is scrolled into the history the phone keeps; 0 on the live screen. */
    val scrolledBack: Int = 0,
    /** The line the cursor stands on, when it asks for a password ([PasswordPrompt]). */
    val asks: String? = null,
) {
    companion object {
        fun of(emulator: TerminalEmulator): TerminalGlance = synchronized(emulator.lock) {
            val line = emulator.cursorLineText()
            TerminalGlance(
                cols = emulator.cols,
                rows = emulator.rows,
                scrolledBack = emulator.scrolledBack,
                asks = if (line.drop(emulator.cursorX).isBlank()) PasswordPrompt.ask(line.take(emulator.cursorX)) else null,
            )
        }
    }
}
