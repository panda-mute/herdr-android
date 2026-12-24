package com.makefunstuff.herdr.ui.terminal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.makefunstuff.herdr.core.terminal.TerminalEmulator
import com.makefunstuff.herdr.core.terminal.TerminalPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grid as Android draws it: the phone's history is a thousand lines tall and wider than the screen. */
class TerminalDrawTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun history(rows: Int = 1500, cols: Int = 160) = TerminalEmulator(cols, rows).apply {
        // Each line a solid block of its own colour, so a pixel says which line it is of.
        for (y in 0 until rows) feed("\u001b[${y + 1};1H\u001b[48;2;${y shr 8};${y and 255};200m" + " ".repeat(cols))
    }

    private fun view(emulator: TerminalEmulator) = TerminalView(instrumentation.targetContext).apply {
        fitToView = false
        this.emulator = emulator
        measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        layout(0, 0, W, H)
    }

    private fun TerminalView.shot(): Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private fun line(pixel: Int): Int = ((pixel shr 16) and 255 shl 8) + ((pixel shr 8) and 255)

    @Test
    fun everyLineThatShowsIsDrawnWhereverItIsScrolled() = instrumentation.runOnMainSync {
        val v = view(history())
        val ground = TerminalPalette.Default.background
        val top = v.shot()
        assertEquals(0, line(top.getPixel(W / 2, 30)))
        v.panToBottom()
        val bottom = v.shot()
        assertEquals(1499, line(bottom.getPixel(W / 2, H - 30)))
        for (shot in listOf(top, bottom)) for (y in 30 until H - 30 step 7) for (x in listOf(30, W / 2, W - 2)) {
            assertTrue("nothing drawn at $x,$y", shot.getPixel(x, y) != ground)
        }
    }

    @Test
    fun aTallHistoryDrawsAsFastAsAScreen() = instrumentation.runOnMainSync {
        fun time(v: TerminalView): Double {
            val canvas = Canvas(Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888))
            repeat(10) { v.draw(canvas) }
            val start = SystemClock.elapsedRealtimeNanos()
            repeat(20) { v.draw(canvas) }
            return (SystemClock.elapsedRealtimeNanos() - start) / 20e6
        }
        val small = time(view(history(rows = 60)))
        val tall = time(view(history()).apply { panToBottom() })
        assertTrue("60 lines take $small ms, 1500 take $tall ms", tall < small * 3 + 2)
    }

    @Test
    fun aFlickKeepsTheHistoryGoingAndATouchStopsIt() {
        lateinit var v: TerminalView
        val at = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float, after: Long) = MotionEvent.obtain(at, at + after, action, W / 2f, y, 0).let { v.onTouchEvent(it); it.recycle() }
        fun first(): Int = line(v.shot().getPixel(W / 2, 40))
        var let = 0
        instrumentation.runOnMainSync {
            v = view(history())
            touch(MotionEvent.ACTION_DOWN, 900f, 0)
            for (i in 1..8) touch(MotionEvent.ACTION_MOVE, 900f - i * 90, i * 8L)
            touch(MotionEvent.ACTION_UP, 180f, 66)
            let = first()
        }
        Thread.sleep(250)
        var later = 0
        instrumentation.runOnMainSync { v.computeScroll(); later = first() }
        assertTrue("it went on from line $let: $later", later > let)
        instrumentation.runOnMainSync { touch(MotionEvent.ACTION_DOWN, 500f, 1000) }
        Thread.sleep(100)
        instrumentation.runOnMainSync { v.computeScroll(); assertEquals(later, first()) }
    }

    /** Draws views as a window does, through the renderer that keeps the rows. */
    private class Screen : AutoCloseable {
        private val reader = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_CPU_READ_OFTEN)
        private val root = RenderNode("root").apply { setPosition(0, 0, W, H) }
        private val renderer = HardwareRenderer().apply { setSurface(reader.surface); setContentRoot(root) }

        fun shot(v: TerminalView): Bitmap {
            v.draw(root.beginRecording())
            root.endRecording()
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            return reader.acquireLatestImage().use { image ->
                Bitmap.wrapHardwareBuffer(image.hardwareBuffer!!, null)!!.copy(Bitmap.Config.ARGB_8888, false)
            }
        }

        override fun close() { renderer.destroy(); reader.close() }
    }

    /** A view that keeps its rows shows, after each of these, what one that draws all of it for the first time does. */
    @Test
    fun rowsKeptFromFrameToFrameLookAsDrawnAnew() = instrumentation.runOnMainSync {
        val emu = TerminalEmulator(160, 400)
        for (y in 1..400) emu.feed("\u001b[$y;1H\u001b[3${y % 8}mline $y \u4f60\u597d \u001b[1mbold\u001b[0;3m italic \u001b[0;44m blue \u001b[0m \u2500\u2502\u2588 \u001b[4munder\u001b[0m")
        val kept = view(emu)
        val steps: List<Pair<String, () -> Unit>> = listOf(
            "first" to {},
            "again" to {},
            "a changed row" to { emu.feed("\u001b[5;1H\u001b[42mCHANGED\u001b[0m") },
            "the cursor" to { emu.feed("\u001b[8;3H") },
            "panned a little" to { kept.shiftPanByRows(3) },
            "panned far" to { kept.panToBottom() },
            "a row at the bottom" to { emu.feed("\u001b[399;1H\u001b[2Knew text") },
            "a match" to { emu.mark = TerminalEmulator.Mark(395, 2, 9) },
            "another size" to { kept.setFontSizeSp(15f); kept.panToBottom() },
            "a smaller grid" to { emu.resize(120, 380) },
            "out of sight and back" to { kept.dispatchWindowVisibilityChanged(View.GONE); kept.dispatchWindowVisibilityChanged(View.VISIBLE) },
        )
        Screen().use { a -> Screen().use { b ->
            for ((what, change) in steps) {
                change()
                val seen = a.shot(kept)
                // The same place in the grid, with nothing kept.
                kept.dispatchWindowVisibilityChanged(View.VISIBLE)
                val anew = b.shot(kept)
                assertTrue("after $what", seen.sameAs(anew))
                assertTrue("something shows after $what", (0 until W step 5).any { seen.getPixel(it, H / 2) != TerminalPalette.Default.background } || (0 until H step 3).any { seen.getPixel(20, it) != TerminalPalette.Default.background })
                a.shot(kept)
            }
        } }
    }

    @Test
    fun aSpinnerCostsLittleAndNothingOutOfSight() = instrumentation.runOnMainSync {
        val emu = TerminalEmulator(160, 60)
        for (y in 1..60) emu.feed("\u001b[$y;1H" + "some text $y ".repeat(12))
        val v = view(emu)
        Screen().use { screen ->
            fun time(change: (Int) -> Unit): Double {
                val node = RenderNode("timed").apply { setPosition(0, 0, W, H) }
                var spent = 0L
                for (i in 0 until 40) {
                    change(i)
                    val start = SystemClock.elapsedRealtimeNanos()
                    v.draw(node.beginRecording()); node.endRecording()
                    spent += SystemClock.elapsedRealtimeNanos() - start
                }
                return spent / 40e6
            }
            screen.shot(v)
            val whole = time { v.dispatchWindowVisibilityChanged(View.VISIBLE) }
            val spinner = time { emu.feed("\u001b[4;1H${"|/-\\"[it % 4]}") }
            assertTrue("all rows $whole ms, one $spinner ms", spinner < whole / 3)
        }
    }

    private companion object {
        const val W = 1080
        const val H = 1700
    }
}
