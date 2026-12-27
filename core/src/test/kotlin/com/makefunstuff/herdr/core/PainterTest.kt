package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.terminal.TerminalCanvas
import com.makefunstuff.herdr.core.terminal.TerminalEmulator
import com.makefunstuff.herdr.core.terminal.TerminalPainter
import com.makefunstuff.herdr.core.terminal.TerminalPalette
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PainterTest {
    private class Recorder : TerminalCanvas {
        val rects = mutableListOf<List<Float>>()
        val texts = mutableListOf<Pair<String, Float>>()
        val colors = mutableListOf<Int>()
        /** Each text with where it was drawn. */
        val places = mutableListOf<Triple<String?, Float, Float>>()
        override fun fillRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int) {
            rects += listOf(left, top, right, bottom)
        }
        override fun drawText(text: String, x: Float, baseline: Float, maxWidth: Float, argb: Int, bold: Boolean, italic: Boolean) {
            texts += text to maxWidth
            colors += argb
            places += Triple(text, x, baseline)
        }
    }

    private fun paint(text: String, cols: Int = 4): Recorder {
        val emu = TerminalEmulator(cols, 2)
        emu.feed(text.toByteArray())
        return Recorder().also { TerminalPainter().paint(emu, it, 10f, 20f, 15f, showCursor = false) }
    }

    @Test
    fun boxLinesAreShapesThatSpanTheirCells() {
        val r = paint("──│█")
        assertTrue(r.texts.isEmpty(), "box and block characters are drawn as shapes, not text: ${r.texts}")
        // Two horizontal lines join edge to edge across cells 0..2.
        assertTrue(r.rects.any { it[0] == 0f && it[2] >= 5f }, "${r.rects}")
        assertTrue(r.rects.any { it[0] <= 15f && it[2] == 20f }, "${r.rects}")
        // The vertical line in cell 2 runs the full cell height; the full block fills cell 3.
        assertTrue(r.rects.any { it[1] == 0f && it[3] == 20f && it[0] in 20f..30f })
        assertTrue(r.rects.contains(listOf(30f, 0f, 40f, 20f)))
    }

    @Test
    fun wideGlyphsGetTwoCellsAndTextGetsOne() {
        val r = paint("a界")
        assertEquals(listOf("a" to 10f, "界" to 20f), r.texts)
    }

    /** Android has no font with them; the text to copy or find stays as the program wrote it. */
    @Test
    fun mediaTrianglesAreDrawnWithGlyphsTheFaceHas() {
        val r = paint("⏴⏵⏶⏷")
        assertEquals(listOf("◀" to 10f, "▶" to 10f, "▲" to 10f, "▼" to 10f), r.texts)
        assertEquals("⏵⏵ on", TerminalEmulator(8, 1).apply { feed("⏵⏵ on") }.lineText(0).trimEnd())
    }

    @Test
    fun minimumContrastLiftsUnreadableTextButNotBoxLines() {
        // White text on a paper-coloured terminal, as Claude Code draws its titles in a light theme.
        val paper = 0xFFFAF8F3.toInt()
        val palette = TerminalPalette(0xFF2A251F.toInt(), paper, 0xFF8C5000.toInt(), TerminalPalette.Default.ansi, minimumContrast = 4.5)
        val emu = TerminalEmulator(4, 1)
        emu.feed("\u001b[38;2;255;255;255mab─".toByteArray())
        val r = Recorder()
        TerminalPainter(palette).paint(emu, r, 10f, 20f, 15f, showCursor = false)
        assertEquals(listOf("a", "b"), r.texts.map { it.first })
        r.colors.forEach { assertTrue(TerminalPainter.contrast(it, paper) >= 4.5, "text lifted to 4.5:1") }
        // Readable colours are left as the program asked.
        assertEquals(0xFF2A251F.toInt(), TerminalPainter.ensureContrast(0xFF2A251F.toInt(), paper, 4.5))
    }

    /** A desktop pane 158 wide or a history a thousand lines tall costs what the phone shows of it, not all of it. */
    @Test
    fun aWindowPaintsOnlyWhatItShows() {
        val emu = TerminalEmulator(40, 300)
        for (y in 0 until 300) emu.feed("\u001b[${y + 1};1H" + "%03d".format(y) + "abcdefghijklmnopqrstuvwxyz")
        val whole = Recorder().also { TerminalPainter().paint(emu, it, 10f, 20f, 15f) }
        val cut = Recorder().also { TerminalPainter().paint(emu, it, 10f, 20f, 15f, window = TerminalPainter.Window(50f, 2000f, 100f, 2100f)) }
        assertEquals(300 * 29, whole.texts.size)
        assertTrue(cut.texts.size <= 9 * 8, "${cut.texts.size} cells for a window of 5 x 5")
        // Every cell the window touches is there: rows 100 to 104, columns 5 to 9.
        for (y in 100..104) for (x in 5..9) {
            assertTrue(Triple(emu.cell(x, y).text, x * 10f, y * 20f + 15f) in cut.places, "cell $x,$y")
        }
    }

    @Test
    fun aWindowThatCutsAWideCharacterStillDrawsIt() {
        val emu = TerminalEmulator(20, 1)
        emu.feed("界".repeat(10))
        // The window starts in column 4, so painting starts at column 3: the second half of the character at 2.
        val r = Recorder().also { TerminalPainter().paint(emu, it, 10f, 20f, 15f, showCursor = false, window = TerminalPainter.Window(40f, 0f, 60f, 20f)) }
        assertEquals(20f, r.places.first().second)
        // Past the grid there is nothing to draw, and nothing breaks.
        val out = Recorder().also { TerminalPainter().paint(emu, it, 10f, 20f, 15f, window = TerminalPainter.Window(900f, 900f, 950f, 950f)) }
        assertTrue(out.texts.isEmpty())
    }

    @Test
    fun rememberedColoursFollowThePalette() {
        fun palette(ground: Long, text: Long) =
            TerminalPalette(text.toInt(), ground.toInt(), 0xFF8C5000.toInt(), TerminalPalette.Default.ansi, minimumContrast = 4.5)
        val emu = TerminalEmulator(3, 1)
        emu.feed("\u001b[38;2;128;128;128ma\u001b[2mb\u001b[0;48;2;30;30;30mc")
        fun colours(p: TerminalPainter) = Recorder().also { p.paint(emu, it, 10f, 20f, 15f, showCursor = false) }.colors
        val light = palette(0xFFFAF8F3, 0xFF2A251F)
        val dark = palette(0xFF101010, 0xFFE0E0E0)
        val painter = TerminalPainter(light)
        val first = colours(painter)
        assertEquals(first, colours(painter), "the same from memory")
        painter.palette = dark
        assertEquals(colours(TerminalPainter(dark)), colours(painter), "another theme's colours are worked out anew")
        painter.palette = light
        assertEquals(first, colours(painter))
    }
}

class LightSurfaceTest {
    private val ground = 0xFFF7F5EF.toInt()
    private fun hex(c: Int) = "%06X".format(c and 0xFFFFFF)

    @Test
    fun darkProgramBackgroundsTurnLightOnALightGround() {
        val p = com.makefunstuff.herdr.core.terminal.TerminalPainter
        // Codex's prompt shade, from a dark aubergine terminal: a light panel near the ground.
        val codex = p.lightSurface(0xFF48273E.toInt(), ground)
        kotlin.test.assertTrue(p.luminance(codex) > 0.75, hex(codex))
        kotlin.test.assertTrue(p.luminance(codex) < p.luminance(ground), hex(codex))
        // Claude's dark diff red keeps its hue: red over green and blue.
        val red = p.lightSurface(0xFF3D0100.toInt(), ground)
        kotlin.test.assertTrue((red shr 16 and 0xFF) > (red shr 8 and 0xFF), hex(red))
        // Light backgrounds stay as the program set them.
        kotlin.test.assertEquals(0xFFDDEEFF.toInt(), p.lightSurface(0xFFDDEEFF.toInt(), ground))
    }
}
