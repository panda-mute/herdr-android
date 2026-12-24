package com.makefunstuff.herdr.ui.agents

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.makefunstuff.herdr.core.chat.AgentFind
import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.ChatTurn
import com.makefunstuff.herdr.ui.common.FindMark
import com.makefunstuff.herdr.ui.coordinator.ChatFindState
import com.makefunstuff.herdr.ui.coordinator.ChatPlaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Find in an agent's chat ([AgentFind]): the bar's state, and the match its list has arrived at. */
@Stable
class AgentFinder {
    val bar = ChatFindState()
    internal var hits by mutableStateOf<List<AgentFind.Hit>>(emptyList())

    /** The current match once its row is in view: its text then brings the words themselves into view. */
    internal var arrived by mutableStateOf<String?>(null)

    /** The turn opened to show a match in its fold, to fold again when find moves on. */
    internal var unfolded: String? = null

    /** How [row]'s words are marked, null while there is nothing to find. */
    fun mark(row: ChatRow): FindMark? {
        if (!bar.open || bar.matches.isEmpty()) return null
        val current = bar.current
        return FindMark(bar.query, here = current != null && row.holds(current), bring = current != null && arrived == current && row.holds(current), item = current)
    }
}

/** Whether the row shows the transcript's item [id]: a call is in its group's row. */
fun ChatRow.holds(id: String): Boolean = when (this) {
    is ChatRow.User -> !pending && !queued && item.id == id
    is ChatRow.Agent -> item.id == id
    is ChatRow.Tools -> tools.any { it.id == id }
    else -> false
}

/**
 * The [AgentFinder] of the chat [key]: looks through [turns] away from the main thread as the words are
 * typed or the agent writes on, and brings [rows]' matching one into view, its turn opened ([opened])
 * when it is folded away. [under] rows sit below the newest in the list; [loading]: an earlier page is on its way.
 */
@Composable
fun rememberAgentFinder(
    key: Any,
    turns: List<ChatTurn>,
    rows: List<ChatRow>,
    under: Int,
    loading: Boolean,
    list: LazyListState,
    opened: SnapshotStateMap<String, Boolean>,
): AgentFinder {
    val finder = remember(key) { AgentFinder() }
    val bar = finder.bar
    val shown by rememberUpdatedState(rows)
    val below by rememberUpdatedState(under)
    val reader = remember(finder, bar.open) { AgentFind.Reader() }
    val asked = remember(finder, bar.open) { arrayOf("") }
    LaunchedEffect(finder, bar.open, bar.query, turns) {
        if (!bar.open) {
            finder.hits = emptyList()
            return@LaunchedEffect
        }
        val query = bar.query
        val hits = withContext(Dispatchers.Default) { AgentFind.hits(turns, query, reader) { ensureActive() } }
        finder.hits = hits
        bar.show(hits.map { it.id }, newQuery = query != asked[0])
        asked[0] = query
    }
    LaunchedEffect(finder, loading) { bar.loading = loading }
    val places = remember(finder, list) {
        ChatPlaces(list) { id -> shown.indexOfLast { it.holds(id) }.takeIf { it >= 0 }?.let { shown.lastIndex - it + below } }
    }
    LaunchedEffect(finder, bar.current) {
        finder.arrived = null
        val hit = bar.current?.let { id -> finder.hits.firstOrNull { it.id == id } }
        if (hit == null) {
            // Closed: the turn stays open, as the reader is looking at it.
            finder.unfolded = null
            return@LaunchedEffect
        }
        finder.unfolded?.takeIf { it != hit.turn }?.let {
            opened.remove(it)
            finder.unfolded = null
        }
        if (hit.inWork && places.indexOf(hit.id) == null) {
            opened[hit.turn] = true
            finder.unfolded = hit.turn
        }
        withTimeoutOrNull(2_000) { snapshotFlow { places.indexOf(hit.id) }.first { it != null } } ?: return@LaunchedEffect
        places.show(hit.id)
        finder.arrived = hit.id
    }
    return finder
}
