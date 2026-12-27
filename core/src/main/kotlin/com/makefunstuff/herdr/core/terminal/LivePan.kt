package com.makefunstuff.herdr.core.terminal

import kotlin.math.max
import kotlin.math.min

/**
 * Where a view stands on a live grid taller than itself: the computer's own size on a phone, or any
 * grid while the keyboard is up and the program hasn't been resized yet.
 */
object LivePan {
    /**
     * How far down to pan, in pixels, so the last line in use sits at the bottom of a view [height]
     * tall with [pad] around the grid. Blank rows under it don't count (a shell with room left under
     * its prompt stays at its top), and the cursor's line is never above the view (an editor at the
     * top of a long file). Caller holds [TerminalEmulator.lock].
     */
    fun top(emu: TerminalEmulator, cellH: Float, height: Float, pad: Float): Float {
        val cursor = if (emu.cursorVisible && emu.scrolledBack == 0) emu.cursorY else null
        // Everything shows: no need to look at the rows.
        if (emu.rows * cellH + 2 * pad <= height) return 0f
        var last = emu.rows - 1
        while (last > (cursor ?: 0) && emu.row(last).all(::isBlank)) last--
        val bottom = (last + 1) * cellH + 2 * pad - height
        return max(0f, if (cursor == null) bottom else min(bottom, cursor * cellH))
    }

    private fun isBlank(cell: Cell): Boolean = cell === Cell.BLANK ||
        cell.text.isNullOrBlank() && cell.bg == Cell.DEFAULT_COLOR && cell.attrs and (Cell.INVERSE or Cell.UNDERLINE) == 0
}
