package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.activity.ClaudeActivity
import com.makefunstuff.herdr.core.activity.CodexActivity
import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.ClaudeTranscript
import com.makefunstuff.herdr.core.chat.CodexTranscript
import com.makefunstuff.herdr.core.chat.Transcript
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the agents' files hold after a rewind, as Claude Code 2.1.358 and Codex 0.180.0 (and older) write it. */
class BranchesTest {
    private fun words(t: Transcript) = t.items().mapNotNull { (it as? ChatItem.User)?.text ?: (it as? ChatItem.Agent)?.text ?: (it as? ChatItem.Tool)?.name }

    private fun asked(id: String, parent: String?, text: String, origin: String = "human") =
        """{"type":"user","uuid":"$id","parentUuid":${parent?.let { "\"$it\"" }},"origin":{"kind":"$origin"},"message":{"role":"user","content":"$text"}}"""

    private fun said(id: String, parent: String, text: String) = """{"type":"assistant","uuid":"$id","parentUuid":"$parent","message":{"content":[{"type":"text","text":"$text"}]}}"""

    private fun claude(vararg lines: String) = ClaudeTranscript().also { t -> t.activity = ClaudeActivity(); lines.forEach(t::feed) }

    @Test
    fun claudeGoesOnFromTheMessageItWentBackTo() {
        val before = arrayOf(asked("u1", null, "one"), said("a1", "u1", "first"), asked("u2", "a1", "two"), said("a2", "u2", "second"), asked("u3", "a2", "three"))
        assertEquals(listOf("one", "first", "two", "second", "three"), words(claude(*before)))
        val after = claude(*before, asked("u4", "a1", "two again"), said("a4", "u4", "other"))
        assertEquals(listOf("one", "first", "two again", "other"), words(after))
        assertEquals(listOf("u1", "u4"), after.activity!!.turns().map { it.id })
        // Back to the very start: its first message has none before it.
        assertEquals(listOf("anew"), words(claude(*before, asked("u5", null, "anew"))))
    }

    @Test
    fun claudesCrossingLinesAreNoRewind() {
        fun call(id: String, parent: String) = """{"type":"assistant","uuid":"$id","parentUuid":"$parent","message":{"content":[{"type":"tool_use","id":"t$id","name":"Read$id","input":{}}]}}"""
        fun result(id: String, parent: String, call: String) = """{"type":"user","uuid":"$id","parentUuid":"$parent","message":{"content":[{"type":"tool_result","tool_use_id":"$call","content":"x"}]}}"""
        val calls = arrayOf(asked("u1", null, "one"), call("c1", "u1"), call("c2", "c1"), result("r1", "c1", "tc1"), result("r2", "c2", "tc2"))
        assertEquals(listOf("one", "Readc1", "Readc2"), words(claude(*calls)))
        // A background job's news, and a message whose parent wasn't read (an earlier page), drop nothing.
        assertEquals(4, words(claude(*calls, asked("u2", "u1", "job done", origin = "task-notification"))).size)
        assertEquals(4, words(claude(*calls, asked("u2", "not-read", "next"))).size)
    }

    private fun item(ordinal: Int, type: String, id: String, text: String) =
        """{"ordinal":$ordinal,"type":"event_msg","payload":{"type":"item_completed","item":{"type":"$type","id":"$id","content":[{"type":"text","text":"$text"}]}}}"""

    private fun meta(ordinal: Int, base: Int?) =
        """{"ordinal":$ordinal,"type":"session_meta","payload":{"id":"x","history_mode":"paginated"${base?.let { ""","history_base":{"thread_id":"x","end_ordinal_exclusive":$it}""" }.orEmpty()}}}"""

    private fun codex(vararg lines: String) = CodexTranscript().also { t -> t.activity = CodexActivity(); lines.forEach(t::feed) }

    @Test
    fun codexKeepsWhatItsNewFileSays() {
        val first = arrayOf(meta(0, null), item(1, "UserMessage", "u1", "one"), item(2, "AgentMessage", "a1", "first"), item(3, "UserMessage", "u2", "two"), item(4, "AgentMessage", "a2", "second"))
        val back = arrayOf(meta(3, 3), item(4, "UserMessage", "u3", "three"), item(5, "AgentMessage", "a3", "third"))
        val t = codex(*first, *back)
        assertEquals(listOf("one", "first", "three", "third"), words(t))
        assertEquals(listOf("u1", "u3"), t.activity!!.turns().map { it.id })
        // Resumed where it ended: all of it. Back again, in the third file: counted along what is left.
        assertEquals(listOf("one", "first", "two", "second", "more"), words(codex(*first, meta(5, 5), item(6, "UserMessage", "u4", "more"))))
        assertEquals(listOf("one", "first", "last"), words(codex(*first, *back, meta(3, 3), item(4, "UserMessage", "u5", "last"))))
        // Back to the start.
        assertEquals(listOf("anew"), words(codex(*first, meta(0, null), item(1, "UserMessage", "u6", "anew"))))
    }

    @Test
    fun olderCodexCountsTheTurnsItTookBack() {
        fun ev(type: String, extra: String) = """{"type":"event_msg","payload":{"type":"$type",$extra}}"""
        fun turn(n: Int) = arrayOf(ev("user_message", """"message":"ask $n""""), ev("agent_message", """"message":"say $n""""))
        assertEquals(
            listOf("ask 1", "say 1", "ask 4", "say 4"),
            words(codex(*turn(1), *turn(2), *turn(3), ev("thread_rolled_back", """"num_turns":2"""), *turn(4))),
        )
    }
}
