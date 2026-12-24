package com.makefunstuff.herdr.ui.design

import android.view.Choreographer
import android.view.View
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.PrefetchRequest
import androidx.compose.foundation.lazy.layout.PrefetchRequestScope
import androidx.compose.foundation.lazy.layout.PrefetchScheduler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * The state of a chat's list, [key]'s own: like `rememberLazyListState`, but it gets the next message
 * ready without keeping the phone awake for it ([ChatPrefetch]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberChatListState(key: Any? = null): LazyListState {
    val view = LocalView.current
    val prefetch = remember(view, key) { ChatPrefetch(view) }
    val state = remember(prefetch) {
        val usual = LazyListPrefetchStrategy()
        LazyListState(prefetchStrategy = object : LazyListPrefetchStrategy by usual {
            override val prefetchScheduler = prefetch
        }).also { prefetch.scrolling = { it.isScrollInProgress } }
    }
    DisposableEffect(prefetch) { onDispose(prefetch::stop) }
    return state
}

/**
 * Prepares the messages a scroll is about to reach in what is left of each frame, as Compose's own
 * scheduler does. That one asks again every frame for as long as a message is expected to take longer
 * than a frame has left. A long answer always is, so a chat scrolled up and left alone kept the main
 * thread running for as long as it was open. Here a message that didn't fit in a few frames waits
 * until the list stands still, and is then prepared whatever it takes.
 */
@OptIn(ExperimentalFoundationApi::class)
private class ChatPrefetch(private val view: View) : PrefetchScheduler, Choreographer.FrameCallback {
    var scrolling: () -> Boolean = { false }
    private val requests = ArrayDeque<PrefetchRequest>()
    private val choreographer = Choreographer.getInstance()
    private var frameStart = 0L
    private var waited = 0
    private var stopped = false
    private var scheduled = false

    private val inFrame = Runnable {
        val interval = (1_000_000_000 / (view.display?.refreshRate?.takeIf { it >= 30f } ?: 60f)).toLong()
        run(until = frameStart + interval)
        when {
            requests.isEmpty() -> scheduled = false
            ++waited < FRAMES -> choreographer.postFrameCallback(this)
            else -> waitForRest()
        }
    }

    private val atRest = Runnable {
        if (scrolling()) return@Runnable waitForRest()
        // One at a time, so a finger put down in between isn't kept waiting.
        run(until = Long.MAX_VALUE, most = 1)
        if (requests.isEmpty()) scheduled = false else waitForRest()
    }

    override fun schedulePrefetch(prefetchRequest: PrefetchRequest) {
        if (stopped) return
        requests.addLast(prefetchRequest)
        waited = 0
        if (scheduled) return
        scheduled = true
        choreographer.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameStart = frameTimeNanos
        // After this frame is drawn: what is left of it is free.
        view.post(inFrame)
    }

    private fun waitForRest() {
        view.postDelayed(atRest, REST_MS)
    }

    private fun run(until: Long, most: Int = Int.MAX_VALUE) {
        if (stopped || view.windowVisibility != View.VISIBLE) return requests.clear()
        val scope = object : PrefetchRequestScope {
            override fun availableTimeNanos(): Long = if (until == Long.MAX_VALUE) until else maxOf(0L, until - System.nanoTime())
        }
        var done = 0
        while (done < most && scope.availableTimeNanos() > 0) {
            val request = requests.firstOrNull() ?: return
            // True: it has more to do, and not the time.
            if (with(request) { scope.execute() }) return
            requests.removeFirstOrNull()
            done++
        }
    }

    fun stop() {
        stopped = true
        requests.clear()
        view.removeCallbacks(inFrame)
        view.removeCallbacks(atRest)
        choreographer.removeFrameCallback(this)
    }

    private companion object {
        /** How many frames a message may ask for before it waits for the list to stand still. */
        const val FRAMES = 4
        const val REST_MS = 120L
    }
}
