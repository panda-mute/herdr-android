package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.api.AgentStatus
import com.makefunstuff.herdr.core.chat.AgentPort
import com.makefunstuff.herdr.core.chat.AgentRewind
import com.makefunstuff.herdr.core.chat.ChatItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Each CLI as it behaved in a terminal: Claude Code 2.1.358, Codex 0.180.0, agy 1.6.4. */
class AgentRewindTest {
    private val rule = "─".repeat(60)

    private abstract inner class Cli(val said: MutableList<String>) : AgentPort {
        var typed = ""
        val pressed = mutableListOf<String>()
        /** null: at the box. Else the message the cursor is on, [said].size for "(current)". */
        var at: Int? = null
        override suspend fun status(paneId: String) = AgentStatus.Idle
        override suspend fun type(paneId: String, text: String) { if (text == "/rewind") at = said.size else said += typed + text }
        override suspend fun prompt(paneId: String, text: String) = true
        override suspend fun keys(paneId: String, keys: List<String>, named: Boolean) = keys.forEach { pressed += it; key(it) }
        override suspend fun read(paneId: String, lines: Int, visible: Boolean, ansi: Boolean) = screen()
        abstract fun key(k: String)
        abstract fun screen(): String
        protected fun back(to: Int) { typed = said[to]; while (said.size > to) said.removeAt(said.lastIndex); at = null }
    }

    private open inner class Claude(vararg said: String, val edits: Boolean = false) : Cli(said.toMutableList()) {
        var option: Int? = null
        var code = false
        private val options get() = listOfNotNull("Restore code and conversation".takeIf { edits }, "Restore conversation", "Restore code".takeIf { edits }, "Summarize from here", "Never mind")
        override fun key(k: String) {
            val o = option
            val a = at
            when {
                o != null -> when (k) {
                    "up" -> option = maxOf(0, o - 1)
                    "down" -> option = o + 1
                    "esc" -> option = null
                    "enter" -> { code = options[o].contains("code"); option = null; back(a!!) }
                }
                a != null -> when (k) {
                    "up" -> at = maxOf(0, a - 1)
                    "esc" -> at = null
                    "enter" -> if (a == said.size) at = null else option = 0
                }
                k == "ctrl+c" -> typed = ""
            }
        }
        override fun screen(): String {
            val o = option
            val a = at
            val top = said.joinToString("\n") { "❯ $it\n● ok" }
            return top + "\n" + when {
                o != null -> "  Rewind\n\n  Restore to the point before you sent this message:\n\n  │ ${said[a!!].chunked(40).joinToString("\n  │ ")}\n  │ (15s ago)\n\n  The conversation goes back to before this message.\n\n" +
                    options.mapIndexed { i, s -> (if (i == o) "  ❯ " else "    ") + "${i + 1}. $s" }.joinToString("\n") + "\n\n  enter to confirm · esc to go back"
                a != null -> "  Rewind\n\n  Restore the code and/or conversation to the point before…\n\n" +
                    (said + "(current)").mapIndexed { i, s -> (if (i == a) "  ❯ " else "    ") + (if (s.length > 40) s.take(39) + "…" else s) + "\n    No code changes" }.joinToString("\n\n") + "\n\n  ↑/↓ to navigate · enter to continue"
                else -> "$rule\n❯ ${typed.ifEmpty { "\u001b[2mTry \"fix lint errors\"\u001b[22m" }}\n$rule\n  ⏵⏵ auto mode on"
            }
        }
    }

    private inner class Codex(vararg said: String) : Cli(said.toMutableList()) {
        private var esc = 0
        override fun key(k: String) {
            val a = at
            when {
                a != null -> when (k) { "left" -> at = maxOf(0, a - 1); "esc" -> at = null; "enter" -> back(a) }
                k == "esc" -> if (++esc == 2) { esc = 0; at = said.lastIndex }
                k == "ctrl+c" -> typed = ""
            }
        }
        override fun screen(): String = said.withIndex().joinToString("\n\n") { (i, s) -> "\u001b[1m› \u001b[0m" + (if (i == at) "\u001b[7m$s\u001b[27m" else s) + "\n\n• ok" } +
            "\n\n› ${typed.ifEmpty { "Ask Codex to do anything" }}\n\n  GPT · ~/src\n" + if (at != null) "  Browsing transcript · ↑↓/jk scroll · ←→/hl prompts · ^t details · ↵ rewind · esc back" else "  ? for shortcuts"
    }

    private inner class Agy(vararg said: String) : Cli(said.toMutableList()) {
        override fun key(k: String) {
            val a = at
            when {
                a != null -> when (k) { "up" -> at = maxOf(0, a - 1); "esc" -> at = null; "enter" -> if (a < said.size) back(a) else at = null }
                k == "ctrl+u" -> typed = ""
            }
        }
        override fun screen(): String = said.joinToString("\n") { "> $it\n  ok" } + "\n$rule\n> $typed\n$rule\n" +
            (at?.let { a -> "Rewind Conversation\n\n" + (said + "(current)").mapIndexed { i, s -> (if (i == a) "> " else "  ") + s + "\n    (just now)" }.joinToString("\n") + "\n\nKeyboard: ↑/↓ Navigate" } ?: "? for shortcuts")
    }

    private fun rewind(cli: Cli, agent: String, index: Int, code: Boolean = false, messages: List<String> = cli.said.toList()) =
        runBlocking { AgentRewind.run(cli, "p", agent, messages, index, code, named = false) }

    @Test
    fun eachAgentGoesBackToTheMessageAndLeavesItsBoxEmpty() {
        for ((agent, cli) in listOf("claude" to Claude("one", "two", "three"), "codex" to Codex("one", "two", "three"), "agy" to Agy("one", "two", "three"))) {
            assertEquals(AgentRewind.Done(codeToo = false, cleared = true), rewind(cli, agent, 1), agent)
            assertEquals(listOf("one"), cli.said, agent)
            assertEquals("", cli.typed, agent)
        }
    }

    @Test
    fun sayingTheSameTwiceGoesToTheOneAskedFor() {
        for ((agent, cli) in listOf("claude" to Claude("go", "x", "go", "go"), "codex" to Codex("go", "x", "go", "go"))) {
            rewind(cli, agent, 2)
            assertEquals(listOf("go", "x", ), cli.said, agent)
        }
    }

    @Test
    fun claudePutsTheCodeBackOnlyWhenAsked() {
        val long = "Rewrite the whole upload path so that it retries, and tell me what you changed in it"
        val both = Claude("one", long, "three", edits = true)
        assertTrue(rewind(both, "claude", 1, code = true).codeToo)
        assertTrue(both.code)
        val words = Claude("one", long, "three", edits = true)
        assertFalse(rewind(words, "claude", 1, code = false).codeToo)
        assertFalse(words.code)
        assertEquals(listOf("one"), words.said)
        // Nothing was edited since: there is only the conversation to restore.
        assertFalse(rewind(Claude("one", "two"), "claude", 1, code = true).codeToo)
    }

    @Test
    fun aMessageItDoesntOfferChangesNothing() {
        for ((agent, cli) in listOf("claude" to Claude("one", "two"), "codex" to Codex("one", "two"), "agy" to Agy("one", "two"))) {
            assertFailsWith<AgentRewind.Failed>(agent) { rewind(cli, agent, 0, messages = listOf("elsewhere", "one", "two")) }
            assertEquals(listOf("one", "two"), cli.said, agent)
            assertEquals(null, cli.at, agent)
            assertFalse("enter" in cli.pressed, agent)
        }
    }

    @Test
    fun wordsWaitingInItsBoxAreLeftAlone() {
        for ((agent, cli) in listOf("claude" to Claude("one"), "codex" to Codex("one"), "agy" to Agy("one"))) {
            cli.typed = "half a thought"
            assertFailsWith<AgentRewind.Failed>(agent) { rewind(cli, agent, 0) }
            assertEquals("half a thought", cli.typed, agent)
            assertEquals(emptyList(), cli.pressed, agent)
        }
    }

    @Test
    fun aMenuThatDoesntOpenIsAnError() {
        val busy = object : Claude("one") { override suspend fun type(paneId: String, text: String) {} }
        assertFailsWith<AgentRewind.Failed> { rewind(busy, "claude", 0) }
        assertEquals(listOf("one"), busy.said)
    }

    @Test
    fun onlyYourOwnWordsAreOffered() {
        val items = listOf(
            ChatItem.User("1", "Fix it"), ChatItem.Agent("2", "ok"), ChatItem.User("3", "/model opus"), ChatItem.User("4", "! ls"),
            ChatItem.User("5", "This session is being continued from a previous conversation that ran out"), ChatItem.User("6", "Thanks"),
        )
        assertEquals(listOf("1", "6"), AgentRewind.points(items).map { it.id })
        assertTrue(AgentRewind.isCommand("claude", " /rewind "))
        assertTrue(AgentRewind.isCommand("agy", "/undo"))
        assertFalse(AgentRewind.isCommand("claude", "/undo"))
        assertFalse(AgentRewind.isCommand("pi", "/rewind"))
    }

    @Test
    fun aCutRowMatchesOnlyItsOwnMessage() {
        assertTrue(AgentRewind.same("Rewrite the upload…", "Rewrite the upload path"))
        assertTrue(AgentRewind.same("first line", "first line\nsecond"))
        assertTrue(AgentRewind.same("wrapped at the edge", "wrapped at\nthe edge"))
        assertFalse(AgentRewind.same("Rewrite", "Rewrite the upload path"))
        assertFalse(AgentRewind.same("a…", "all of it"))
    }
}
