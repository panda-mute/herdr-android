package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.host.Images
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Find in an agent's chat: which of its messages and calls hold what was typed, and where in a text
 * the words are, to mark them. Case, accents, curly quotes and full-width letters don't matter.
 */
object AgentFind {
    /** An item that holds the words: its [id], the [turn] it is in, and whether that turn's fold ([ChatTurn.work]) hides it. */
    data class Hit(val id: String, val turn: String, val inWork: Boolean)

    /**
     * What find reads, kept while the bar is open: an item's words are worked out once, so the next
     * letter typed, or the agent's next line, only looks through them.
     */
    class Reader {
        private class Read(val item: ChatItem, val folded: String)

        private val seen = ConcurrentHashMap<String, Read>()

        internal fun folded(item: ChatItem): String {
            seen[item.id]?.takeIf { it.item === item }?.let { return it.folded }
            return fold(words(item)).also { seen[item.id] = Read(item, it) }
        }
    }

    /**
     * The items of [turns] that hold [query], oldest first: what you said, what the agent said, and
     * its calls by the line their row shows (a command, a path). Not a call's output or its thoughts,
     * which the chat keeps folded. [onTurn] runs before each turn, for a caller that may have moved on.
     */
    fun hits(turns: List<ChatTurn>, query: String, reader: Reader = Reader(), onTurn: () -> Unit = {}): List<Hit> {
        val q = fold(query.trim())
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Hit>()
        for (turn in turns) {
            onTurn()
            fun look(item: ChatItem, inWork: Boolean) {
                if (reader.folded(item).contains(q)) out += Hit(item.id, turn.key, inWork)
            }
            turn.user?.let { look(it, false) }
            turn.work.forEach { look(it, true) }
            turn.answer.forEach { look(it, false) }
        }
        return out
    }

    /** Where [query] is in [text], in order and not overlapping. */
    fun ranges(text: String, query: String): List<IntRange> {
        val q = fold(query.trim())
        if (q.isEmpty() || text.length < q.length) return emptyList()
        val t = fold(text)
        val out = ArrayList<IntRange>()
        var at = t.indexOf(q)
        while (at >= 0) {
            out += at until at + q.length
            at = t.indexOf(q, at + q.length)
        }
        return out
    }

    /** The words of [item] as the chat shows them: an agent's Markdown without its markers. */
    fun words(item: ChatItem): String = when (item) {
        // A voice message shows as one, not as its path.
        is ChatItem.User -> if (VoiceNotes.mentioned(item.text) != null) "" else Images.split(item.text).text
        is ChatItem.Agent -> Markdown.parse(item.text).joinToString("\n") { b ->
            when (b) {
                is Markdown.Block.Heading -> b.text.joined()
                is Markdown.Block.Paragraph -> b.text.joined()
                is Markdown.Block.ListItem -> b.text.joined()
                is Markdown.Block.Quote -> b.text.joined()
                is Markdown.Block.Code -> b.text
                is Markdown.Block.Table -> b.rows.joinToString("\n") { it.joinToString("\n") }
                Markdown.Block.Rule -> ""
            }
        }
        is ChatItem.Tool -> item.summary.lineSequence().firstOrNull().orEmpty()
        is ChatItem.Reasoning, is ChatItem.Notice -> ""
    }

    private fun List<Markdown.Span>.joined() = joinToString("") { it.text }

    /** [s] as find compares it, one character for one, so a place in it is the same place in [s]. */
    fun fold(s: String): String {
        val out = CharArray(s.length)
        for (i in s.indices) out[i] = fold(s[i])
        return String(out)
    }

    private fun fold(c: Char): Char = when {
        c.code < 0x80 -> if (c in 'A'..'Z') c + 32 else c
        c in QUOTES -> '\''
        c in DOUBLE_QUOTES -> '"'
        // Full-width letters, digits and marks, as a Chinese keyboard types them.
        c in '\uFF01'..'\uFF5E' -> fold((c.code - 0xFEE0).toChar())
        c == '\u3000' || c == '\u00A0' -> ' '
        // Latin with accents, Greek, Cyrillic: the letter without them.
        c.code < 0x530 || c in '\u1E00'..'\u1FFF' -> letters.getOrPut(c) {
            Normalizer.normalize(c.toString(), Normalizer.Form.NFD).first().lowercaseChar()
        }
        else -> c
    }

    private val letters = ConcurrentHashMap<Char, Char>()
    private const val QUOTES = "‘’‚‛′"
    private const val DOUBLE_QUOTES = "“”„‟″"
}
