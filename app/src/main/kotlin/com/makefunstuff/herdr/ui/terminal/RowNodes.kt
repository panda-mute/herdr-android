package com.makefunstuff.herdr.ui.terminal

import android.graphics.Canvas
import android.graphics.RenderNode
import android.os.Build
import androidx.annotation.RequiresApi

/** The rows of a terminal as drawn, each kept by the system's renderer until it changes. */
@RequiresApi(Build.VERSION_CODES.Q)
internal class RowNodes {
    private var nodes = emptyArray<RenderNode>()

    fun ensure(places: Int) {
        if (nodes.size >= places) return
        nodes = Array(places) { i -> nodes.getOrElse(i) { RenderNode("terminal row").apply { clipToBounds = false } } }
    }

    /** False when the system let go of the drawing. */
    fun has(place: Int): Boolean = nodes[place].hasDisplayList()

    /** Draws the row in [place] anew, [width] by [height] with its top at [top], from its own top left. */
    inline fun record(place: Int, top: Int, width: Int, height: Int, draw: (Canvas) -> Unit) {
        val node = nodes[place]
        node.setPosition(0, top, width, top + height)
        val canvas = node.beginRecording(width, height)
        try { draw(canvas) } finally { node.endRecording() }
    }

    fun draw(place: Int, canvas: Canvas) = canvas.drawRenderNode(nodes[place])

    fun clear() = nodes.forEach { it.discardDisplayList() }
}
