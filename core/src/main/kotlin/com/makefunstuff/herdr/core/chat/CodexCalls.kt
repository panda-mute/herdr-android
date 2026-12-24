package com.makefunstuff.herdr.core.chat

import kotlinx.serialization.json.JsonObject

/**
 * Which raw Codex calls to show while they run, in a session that logs completed items. Such a
 * session says nothing of a command until it ended, minutes later for a build; its raw call comes
 * first, in most versions with the id the item will have, so it can stand there until the item takes
 * its place. A version that numbers its items apart would show everything twice: at the first item
 * that belongs to no call the raw ones go, until an item proves the ids are the same.
 */
internal class CodexCalls {
    private val seen = HashSet<String>()
    private val open = LinkedHashSet<String>()
    private var same: Boolean? = null

    /** A raw call [payload] came: whether to show it. */
    fun started(payload: JsonObject): Boolean {
        val id = payload.str("call_id") ?: return false
        // More input to a command that is already shown.
        if (payload.str("name") == "write_stdin" || !seen.add(id) || same == false) return false
        open += id
        return true
    }

    /** The call [id] gave its output: whether it ends it (a plan, a refused edit), its item not having come first. */
    fun returned(id: String): Boolean = open.remove(id)

    /** A completed [item] of something it did came; the raw calls to take out again. */
    fun completed(item: JsonObject): Set<String> {
        if (item.str("type") !in ACTIONS) return emptySet()
        val id = item.str("id") ?: return emptySet()
        if (id in seen) {
            same = true
            open -= id
        } else if (same != true && open.isNotEmpty()) {
            same = false
            return open.toSet().also { open.clear() }
        }
        return emptySet()
    }

    private companion object {
        val ACTIONS = setOf("CommandExecution", "FileChange", "McpToolCall", "WebSearch", "ImageView", "Extension")
    }
}
