package com.makefunstuff.herdr.core.terminal

/**
 * What a view last drew of a grid, so it draws again only the rows that changed, and nothing when none
 * that shows did. A busy agent sends a dozen frames a second and most change a line or two: its spinner,
 * its clock, its status line.
 *
 * Callers hold [TerminalEmulator.lock].
 */
class DrawnRows {
    private class Row(val y: Int, val from: Int, val cells: Array<Cell>)

    /** What is drawn besides the rows. */
    private data class Around(
        val cols: Int, val rows: Int, val shown: TerminalPainter.Shown,
        val cursorX: Int, val cursorY: Int, val cursor: Boolean, val mark: TerminalEmulator.Mark?, val top: Long,
    )

    private var rows = arrayOfNulls<Row>(0)
    private var around: Around? = null

    /** The place row [y] is kept in, of [places]: neighbours never share one while they all show. */
    fun place(y: Int): Int = y % rows.size

    /** Forgets everything: the colours, the face or its size changed, or the drawing itself was lost. */
    fun clear() {
        rows.fill(null)
        around = null
    }

    /** Starts a drawing of [shown]; returns how many places its rows need. */
    fun begin(emu: TerminalEmulator, shown: TerminalPainter.Shown): Int {
        val need = shown.endRow - shown.firstRow
        if (need > rows.size) {
            rows = arrayOfNulls(need + SPARE)
            around = null
        }
        around = around(emu, shown)
        return rows.size
    }

    /** Whether row [y] has to be drawn again; from now on it counts as drawn. */
    fun take(emu: TerminalEmulator, y: Int, shown: TerminalPainter.Shown): Boolean {
        val line = emu.row(y)
        val from = from(shown)
        val to = to(emu, shown)
        if (same(rows[place(y)], y, line, from, to)) return false
        rows[place(y)] = Row(y, from, line.copyOfRange(from, to))
        return true
    }

    /** Whether the view already shows all of [shown] as it is now. */
    fun upToDate(emu: TerminalEmulator, shown: TerminalPainter.Shown): Boolean {
        if (around == null || around != around(emu, shown)) return false
        val from = from(shown)
        val to = to(emu, shown)
        return (shown.firstRow until shown.endRow).all { y -> same(rows[place(y)], y, emu.row(y), from, to) }
    }

    private fun around(emu: TerminalEmulator, shown: TerminalPainter.Shown) = Around(
        emu.cols, emu.rows, shown, emu.cursorX, emu.cursorY, emu.cursorVisible && emu.scrolledBack == 0,
        emu.mark, if (emu.mark == null) 0 else emu.topLine,
    )

    // A cell more on each side than is drawn: half a wide character at an edge is drawn whole.
    private fun from(shown: TerminalPainter.Shown) = (shown.firstCol - 1).coerceAtLeast(0)
    private fun to(emu: TerminalEmulator, shown: TerminalPainter.Shown) = (shown.endCol + 1).coerceAtMost(emu.cols)

    private fun same(row: Row?, y: Int, line: Array<Cell>, from: Int, to: Int): Boolean {
        if (row == null || row.y != y || row.from != from || row.cells.size != to - from) return false
        for (x in from until to) {
            val a = row.cells[x - from]
            val b = line[x]
            if (a !== b && a != b) return false
        }
        return true
    }

    private companion object {
        /** A few more places than needed, so a pan that shows one row more doesn't start over. */
        const val SPARE = 4
    }
}

/**
 * How often a live terminal is drawn. An agent at work sends frames as fast as its spinner turns, all day,
 * and nobody reads them that fast: they are drawn ten times a second, the latest each time. While someone
 * types, scrolls or touches, every frame is drawn as it comes, so the answer to a key shows at once.
 */
class TerminalPace {
    private var usedAt = Long.MIN_VALUE / 2

    /** Someone used the terminal at [now] (milliseconds of any steady clock). */
    fun used(now: Long) { usedAt = now }

    /** How long to wait after drawing a frame at [now] before the next; 0 for not at all. */
    fun pause(now: Long): Long = if (now - usedAt < IN_USE_MS) 0 else WATCHING_MS

    companion object {
        const val WATCHING_MS = 100L
        const val IN_USE_MS = 2_000L
    }
}
