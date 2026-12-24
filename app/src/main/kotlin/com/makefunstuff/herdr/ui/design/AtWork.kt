package com.makefunstuff.herdr.ui.design

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.cos

/*
 * What moves for as long as an agent works: minutes to hours, on a screen someone may leave open. An
 * ordinary endless animation composes and draws at the display's full rate all that time (144 times a
 * second on some phones). These move about 12 times a second, all in the same frame, and only draw.
 */

private const val STEP_MS = 80L

/** A turn of the arc: twelve steps, as a clock's hand. */
private const val TURN_MS = 960L

/** One window's time in steps of [STEP_MS]. Whoever holds [turning] moves it for all; when they leave, the next does. */
private class Steps {
    val time = mutableLongStateOf(0L)
    val turning = Mutex()
}

/** By window: each has a frame clock of its own, and one out of sight stops while another goes on. */
private val stepsOf = WeakHashMap<MonotonicFrameClock, Steps>()

/** Time in steps, the same for all in this window. Read it while drawing, not while composing. */
@Composable
private fun rememberSteps(): LongState {
    val clock = rememberCoroutineScope().coroutineContext[MonotonicFrameClock]
    val steps = remember(clock) { synchronized(stepsOf) { if (clock == null) Steps() else stepsOf.getOrPut(clock) { Steps() } } }
    LaunchedEffect(steps) {
        // Animations are turned off on this phone: it stands still.
        if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        steps.turning.withLock {
            while (true) {
                val now = withFrameMillis { it }
                steps.time.longValue = now - now % STEP_MS
                delay(STEP_MS - now % STEP_MS)
            }
        }
    }
    return steps.time
}

/** Fades down to [low] and back every 1.4 s, as a breath: the mark of what runs now. */
@Composable
fun Modifier.breathing(low: Float = 0.3f): Modifier {
    val time = rememberSteps()
    return graphicsLayer {
        val phase = (time.longValue % 1_400) / 1_400f
        alpha = low + (1f - low) * (0.5f + 0.5f * cos(2 * PI * phase).toFloat())
    }
}

/** The small turning arc before a step that runs. */
@Composable
fun RunningMark(color: Color, size: Dp = 13.dp, width: Dp = 1.5.dp) {
    val time = rememberSteps()
    Spacer(
        Modifier.progressSemantics().size(size).drawBehind {
            val stroke = width.toPx()
            drawArc(
                color, startAngle = (time.longValue % TURN_MS) * 360f / TURN_MS - 90f, sweepAngle = 270f, useCenter = false,
                topLeft = Offset(stroke / 2, stroke / 2), size = Size(this.size.width - stroke, this.size.height - stroke), style = Stroke(stroke),
            )
        },
    )
}
