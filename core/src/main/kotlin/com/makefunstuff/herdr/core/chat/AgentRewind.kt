package com.makefunstuff.herdr.core.chat

import kotlinx.coroutines.delay
import java.io.IOException

/**
 * Goes back to before one of your messages, by the agent's own rewind: Claude Code's and agy's
 * `/rewind` menu, Codex's Esc Esc. Every key is pressed on a screen just read: the message under the
 * cursor must be the one asked for, or it leaves the menu again with nothing changed.
 */
object AgentRewind {
    /** The agents whose rewind this knows. */
    fun supports(agent: String?): Boolean = agent == "claude" || agent == "codex" || AgySettings.supports(agent)

    /** Whether it can also put the files back as they were (only what its own edit tools changed). */
    fun restoresCode(agent: String?): Boolean = agent == "claude"

    /** A message that is only the agent's own command for it, which would open a menu the chat can't show. */
    fun isCommand(agent: String?, text: String): Boolean =
        supports(agent) && (text.trim() == "/rewind" || (AgySettings.supports(agent) && text.trim() == "/undo"))

    /** What of [items] the agent can go back to: your own words, not its commands or shell lines. */
    fun points(items: List<ChatItem>): List<ChatItem.User> =
        items.filterIsInstance<ChatItem.User>().filter { it.text.isNotBlank() && it.text[0] != '/' && it.text[0] != '!' && !it.text.startsWith(SUMMARY) }

    /** It couldn't, and nothing changed. */
    class Failed(message: String) : IOException(message)

    /** [codeToo]: the files went back as well. [cleared]: its message box, where the agent puts the message back, is empty again. */
    data class Done(val codeToo: Boolean, val cleared: Boolean)

    /**
     * Goes back to before [messages]`[index]` ([points], as the agent has them, oldest first), with [code] the
     * files too where the agent changed any since. Throws [Failed] when it isn't sure of the message.
     */
    suspend fun run(api: AgentPort, paneId: String, agent: String, messages: List<String>, index: Int, code: Boolean, named: Boolean): Done =
        AgentInput.alone(paneId) {
            val cli = when {
                agent == "claude" -> Claude
                agent == "codex" -> Codex
                AgySettings.supports(agent) -> Agy
                else -> throw Failed("This agent has no rewind the app knows.")
            }
            Driver(api, paneId, named).run(cli, messages, index, code)
        }

    /** What sets the three apart, read off their screens. */
    private interface Cli {
        /** What starts the line you type on. */
        val prompt: Char
        /** The key that empties the box. */
        val clear: String
        /** The key to the message before. */
        val older: String
        /** The message the rewind's cursor is on; null when its menu isn't there, "" when it is on none. */
        fun picked(lines: List<AnsiScreen.Line>): String?
    }

    private object Claude : Cli {
        override val prompt = '❯'
        override val clear = "ctrl+c"
        override val older = "up"
        override fun picked(lines: List<AnsiScreen.Line>) = menu(lines, "Restore the code and/or conversation to the point before", prompt)
    }

    private object Agy : Cli {
        override val prompt = '>'
        override val clear = "ctrl+u"
        override val older = "up"
        override fun picked(lines: List<AnsiScreen.Line>) = menu(lines, "Rewind Conversation", prompt)
    }

    private object Codex : Cli {
        override val prompt = '›'
        override val clear = "ctrl+c"
        override val older = "left"
        override fun picked(lines: List<AnsiScreen.Line>): String? {
            if (lines.none { it.text.contains("Browsing transcript") && it.text.contains("rewind") }) return null
            // The message is drawn reversed, from after its "›" on.
            return lines.map { it.only(AnsiScreen.REVERSE).trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        }
    }

    /** The cursor's row under [title] in a menu of messages; the last, "(current)", is none. */
    private fun menu(lines: List<AnsiScreen.Line>, title: String, cursor: Char): String? {
        val from = lines.indexOfLast { it.text.trim().startsWith(title) }.takeIf { it >= 0 } ?: return null
        val row = lines.drop(from + 1).firstOrNull { it.text.trimStart().startsWith(cursor) } ?: return ""
        return row.text.trimStart().drop(1).trim().takeIf { it != "(current)" }.orEmpty()
    }

    private class Driver(private val api: AgentPort, private val paneId: String, private val named: Boolean) {
        private suspend fun screen() = AnsiScreen.lines(api.read(paneId, lines = 200, visible = true, ansi = true))
        private suspend fun press(key: String) = api.keys(paneId, listOf(key), named)

        /** Reads until [done] says so, for up to [ms]; null when it never did. */
        private suspend fun <T : Any> wait(ms: Long, done: (List<AnsiScreen.Line>) -> T?): T? {
            var waited = 0L
            while (true) {
                done(screen())?.let { return it }
                if (waited >= ms) return null
                delay(STEP_MS)
                waited += STEP_MS
            }
        }

        suspend fun run(cli: Cli, messages: List<String>, index: Int, code: Boolean): Done {
            // Words left in its box would be sent along with the command, or emptied by Esc.
            if (box(screen(), cli.prompt)?.isNotEmpty() == true) throw Failed("There are unsent words in its message box. Send or clear them in the terminal first.")
            if (cli === Codex) {
                press("esc")
                delay(STEP_MS)
                press("esc")
            } else {
                api.type(paneId, "/rewind")
            }
            wait(OPEN_MS) { cli.picked(it) } ?: throw Failed("Its rewind didn't open. Look at its terminal.")
            try {
                pick(cli, messages, index)
            } catch (e: Failed) {
                press("esc")
                throw e
            }
            press("enter")
            val codeToo = if (cli === Claude) confirm(messages[index], code) else false
            // Back at its box, the message in it.
            val back = wait(DONE_MS) { s -> if (cli.picked(s) != null) null else box(s, cli.prompt)?.takeIf { it.isNotEmpty() && same(it, messages[index]) } }
                ?: throw IOException("It may have gone back, but its screen doesn't say so. Look at its terminal.")
            return Done(codeToo, back.isEmpty() || clear(cli))
        }

        /** The cursor onto [messages]`[index]`: the same words said later are passed by. */
        private suspend fun pick(cli: Cli, messages: List<String>, index: Int) {
            var pass = messages.drop(index + 1).count { same(it, messages[index]) }
            var last = screen()
            repeat(messages.size * 2 + EXTRA_ROWS) {
                val on = cli.picked(last) ?: throw Failed("Its rewind closed. Nothing changed.")
                if (on.isNotEmpty() && same(on, messages[index]) && pass-- == 0) return
                press(cli.older)
                val was = last.map { it.text to it.only(AnsiScreen.REVERSE) }
                last = wait(MOVE_MS) { s -> s.takeIf { now -> now.map { it.text to it.only(AnsiScreen.REVERSE) } != was } }
                    ?: throw Failed("It doesn't offer to go back to that message. Nothing changed.")
            }
            throw Failed("That message isn't in its list. Nothing changed.")
        }

        /** Claude's second question: what to restore. True when the code goes back too. */
        private suspend fun confirm(message: String, code: Boolean): Boolean {
            suspend fun leave(why: String): Nothing {
                press("esc"); delay(STEP_MS); press("esc")
                throw Failed(why)
            }
            val options = wait(OPEN_MS) { s -> restoreOptions(s) } ?: leave("It didn't ask what to restore. Nothing changed.")
            if (!same(options.quoted, message)) leave("It asked about another message. Nothing changed.")
            val both = options.labels.indexOf("Restore code and conversation").takeIf { code && it >= 0 }
            val to = both ?: options.labels.indexOf("Restore conversation").takeIf { it >= 0 } ?: leave("It doesn't offer to restore the conversation. Nothing changed.")
            var at = options.cursor
            while (at != to) {
                val next = if (to > at) at + 1 else at - 1
                press(if (to > at) "down" else "up")
                wait(MOVE_MS) { s -> restoreOptions(s)?.takeIf { it.cursor == next } } ?: leave("Its menu didn't move. Nothing changed.")
                at = next
            }
            press("enter")
            return both != null
        }

        /** Empties its box: the app has the message now, and the next one would be written behind it. */
        private suspend fun clear(cli: Cli): Boolean {
            repeat(if (cli.clear == "ctrl+c") 1 else 6) {
                press(cli.clear)
                if (wait(CLEAR_MS) { s -> box(s, cli.prompt)?.takeIf { it.isEmpty() } } != null) return true
            }
            return false
        }
    }

    private class Options(val quoted: String, val labels: List<String>, val cursor: Int)

    private fun restoreOptions(lines: List<AnsiScreen.Line>): Options? {
        val from = lines.indexOfLast { it.text.trim().startsWith("Restore to the point before you sent this message") }.takeIf { it >= 0 } ?: return null
        val below = lines.drop(from + 1).map { it.text.trim() }
        val quote = below.takeWhile { !OPTION.matches(it) }.filter { it.startsWith("│") }.map { it.drop(1).trim() }
        val rows = below.mapNotNull { OPTION.matchEntire(it) }
        val cursor = rows.indexOfFirst { it.groupValues[1].isNotEmpty() }
        if (rows.isEmpty() || cursor < 0) return null
        // Its last line is the time: "(30s ago)".
        return Options(quote.filterNot { AGO.matches(it) }.joinToString(" "), rows.map { it.groupValues[2] }, cursor)
    }

    /**
     * What is typed in the agent's message box; "" when it is empty (or holds only a hint, drawn dim),
     * null when no box is on screen: the last line that starts with its [prompt], down to the rule or
     * the blank line under it.
     */
    internal fun box(lines: List<AnsiScreen.Line>, prompt: Char): String? {
        val at = lines.indexOfLast { it.text.trimStart().startsWith(prompt) }.takeIf { it >= 0 } ?: return null
        val rows = lines.drop(at).withIndex().takeWhile { (i, l) -> i == 0 || (l.text.isNotBlank() && !isRule(l.text)) }.map { it.value }
        val typed = rows.joinToString(" ") { it.only(AnsiScreen.DIM, not = true).trim() }.trim().removePrefix(prompt.toString()).trim()
        return if (HINTS.any { typed == it }) "" else typed
    }

    private fun isRule(line: String): Boolean = line.trim().let { t -> t.length >= 10 && t.all { it == '─' || it == '━' } }

    /**
     * Whether the agent's screen shows [message] as [shown]: its spaces and line breaks are the
     * screen's own, and a long one is cut with "…".
     */
    internal fun same(shown: String, message: String): Boolean {
        val s = squeeze(shown)
        val m = squeeze(message)
        if (s.isEmpty() || m.isEmpty()) return false
        val cut = s.removeSuffix("…").removeSuffix("...")
        if (s == m || (cut != s && cut.length >= 8 && m.startsWith(cut))) return true
        // Several lines, of which a menu's row shows the first.
        val first = squeeze(message.trim().lineSequence().first())
        return first != m && s == first
    }

    private fun squeeze(s: String) = s.filterNot { it.isWhitespace() }

    private val OPTION = Regex("(❯)?\\s*\\d+\\.\\s+(.+)")
    private val AGO = Regex("\\(.*\\)")
    private val HINTS = setOf("Ask Codex to do anything")
    private const val SUMMARY = "This session is being continued from a previous conversation"

    /** Rows of the agent's list that aren't messages in the chat (its commands). */
    private const val EXTRA_ROWS = 20
    private const val STEP_MS = 120L
    private const val MOVE_MS = 1_200L
    private const val CLEAR_MS = 1_200L
    private const val OPEN_MS = 5_000L
    private const val DONE_MS = 10_000L
}
