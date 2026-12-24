package com.makefunstuff.herdr.core.chat

/** An agent's screen as herdr reads it with its colours (`pane.read` with `format: ansi`): its lines, and how each character is drawn. */
internal object AnsiScreen {
    const val DIM = 1
    const val ITALIC = 2
    const val REVERSE = 4

    class Line(val text: String, private val styles: IntArray) {
        fun has(at: Int, style: Int): Boolean = styles[at] and style != 0

        /** The characters drawn in [style] (or, [not], in none of it), in order. */
        fun only(style: Int, not: Boolean = false): String = text.filterIndexed { i, _ -> has(i, style) != not }
    }

    fun lines(ansi: String): List<Line> {
        val out = ArrayList<Line>()
        val text = StringBuilder()
        val styles = ArrayList<Int>()
        var style = 0
        fun end() {
            out += Line(text.toString(), styles.toIntArray())
            text.clear(); styles.clear()
        }
        var i = 0
        while (i < ansi.length) {
            val c = ansi[i]
            when {
                c == '\u001b' && ansi.getOrNull(i + 1) == '[' -> {
                    var j = i + 2
                    while (j < ansi.length && ansi[j] !in '@'..'~') j++
                    if (ansi.getOrNull(j) == 'm') style = sgr(ansi.substring(i + 2, j), style)
                    i = j
                }
                c == '\u001b' && ansi.getOrNull(i + 1) == ']' -> {
                    // An OSC (a link, a title) runs to BEL or ESC \\.
                    var j = i + 2
                    while (j < ansi.length && ansi[j] != '\u0007' && !(ansi[j] == '\u001b' && ansi.getOrNull(j + 1) == '\\')) j++
                    i = if (ansi.getOrNull(j) == '\u001b') j + 1 else j
                }
                c == '\u001b' -> i++
                c == '\n' -> end()
                c == '\r' -> {}
                else -> { text.append(c); styles += style }
            }
            i++
        }
        if (text.isNotEmpty()) end()
        return out
    }

    /** The style after the SGR parameters [params], skipping the colours' own numbers (`38;2;r;g;b`). */
    private fun sgr(params: String, style: Int): Int {
        var on = style
        val p = params.split(';', ':').map { it.toIntOrNull() ?: 0 }
        var k = 0
        while (k < p.size) {
            when (p[k]) {
                0 -> on = 0
                2 -> on = on or DIM
                22 -> on = on and DIM.inv()
                3 -> on = on or ITALIC
                23 -> on = on and ITALIC.inv()
                7 -> on = on or REVERSE
                27 -> on = on and REVERSE.inv()
                38, 48, 58 -> k += when (p.getOrNull(k + 1)) { 2 -> 4; 5 -> 2; else -> 0 }
            }
            k++
        }
        return on
    }
}
