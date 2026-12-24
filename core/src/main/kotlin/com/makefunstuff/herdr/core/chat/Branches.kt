package com.makefunstuff.herdr.core.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Where a transcript goes back to an earlier point. The agents keep what was said after it in their
 * files (you rewound, and said something else): a reader that only appends would show both.
 */
internal interface Branches {
    /** Reads [obj], the file's line [line]: when the conversation goes on from an earlier line there, that line (0: from its start), else null. */
    fun at(obj: JsonObject, line: Int): Int?
}

/** Claude Code's lines each name the one before them: a message of yours that names an earlier one goes on from there. */
internal class ClaudeBranches : Branches {
    private val lines = HashMap<String, Int>()

    override fun at(obj: JsonObject, line: Int): Int? {
        val uuid = obj.str("uuid") ?: return null
        lines[uuid] = line
        if (!isPrompt(obj)) return null
        val parent = obj.str("parentUuid")
            // Its first message, rewritten. Only one surely typed: other lines may start afresh too.
            ?: return if (line > 1 && obj.obj("origin")?.str("kind") == "human") 0 else null
        // Unknown: before what was read of the file. Nothing is dropped on a guess.
        return lines[parent]
    }

    /** Words of yours. A call's result isn't: those hang off calls made side by side, whose lines cross. */
    private fun isPrompt(obj: JsonObject): Boolean {
        if (obj.str("type") != "user" || obj.bool("isMeta") || obj.bool("isSidechain") || obj.bool("isCompactSummary")) return false
        if (obj.obj("origin")?.str("kind")?.let { it != "human" } == true) return false
        val content = obj.obj("message")?.get("content") ?: return false
        return content is JsonPrimitive || (content is JsonArray && content.none { (it as? JsonObject)?.str("type") == "tool_result" })
    }
}

/**
 * Codex goes on in a new file, whose first line says how much of the thread it keeps
 * (`history_base.end_ordinal_exclusive`; none of it when it doesn't say). Before that it logged how
 * many turns it took back (`thread_rolled_back`).
 */
internal class CodexBranches : Branches {
    /** The thread's lines so far: the ordinal Codex gave each, and where it was read. */
    private val ordinals = ArrayList<Pair<Long, Int>>()
    private val asked = ArrayList<Int>()
    private var items = false

    override fun at(obj: JsonObject, line: Int): Int? {
        val payload = obj.obj("payload")
        val type = payload?.str("type")
        var back: Int? = null
        val ordinal = (obj["ordinal"] as? JsonPrimitive)?.longOrNull
        if (obj.str("type") == "session_meta" && ordinal != null && payload?.str("history_mode") == "paginated") {
            val keeps = (payload.obj("history_base")?.get("end_ordinal_exclusive") as? JsonPrimitive)?.longOrNull ?: 0
            back = ordinals.firstOrNull { it.first >= keeps }?.let { it.second - 1 }
        }
        if (obj.str("type") == "event_msg") when (type) {
            // Recent versions log a message as an item, some as an event too: counted once.
            "item_completed" -> if (payload.obj("item")?.str("type") == "UserMessage") {
                if (!items) { items = true; asked.clear() }
                asked += line
            }
            "user_message" -> if (!items) asked += line
            "thread_rolled_back" -> {
                val n = (payload["num_turns"] as? JsonPrimitive)?.longOrNull?.toInt() ?: 0
                if (n > 0 && asked.isNotEmpty()) back = (asked.getOrNull(asked.size - n) ?: asked.first()) - 1
            }
        }
        if (back != null) {
            ordinals.removeAll { it.second > back }
            asked.removeAll { it > back }
        }
        if (ordinal != null) ordinals += ordinal to line
        return back
    }
}
