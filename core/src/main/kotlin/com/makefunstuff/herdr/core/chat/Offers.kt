/*
 * Adapted from Alma (https://github.com/yetone/alma), android-native/…/agents/AgentReplies.kt.
 * Copyright (c) 2025-2026 yetone. MIT License: see THIRD_PARTY_NOTICES.md.
 */
package com.makefunstuff.herdr.core.chat

/**
 * What an agent offered to do next, read out of its last message ("Want me to push it?", "要不要我
 * 顺便把 Android 也改掉？") and turned round into what you would say: "Push it", "把 Android 也改掉".
 * Words are all it goes by, so an offer is put in the message box to look over, never sent by itself.
 */
object Offers {
    /** At most this many from one message: a row, not a list. */
    const val LIMIT = 3

    /** The offers of the chat's last turn; none before the agent has answered it. */
    fun of(turns: List<ChatTurn>): List<String> {
        val said = turns.lastOrNull()?.answer?.lastOrNull { it is ChatItem.Agent } as? ChatItem.Agent ?: return emptyList()
        return of(said.text)
    }

    fun of(text: String): List<String> =
        sentences(plain(text)).mapNotNull(::offer).distinct().take(LIMIT).toList()

    private val FENCE = Regex("```[\\s\\S]*?(```|$)")
    private val CODE = Regex("`([^`\n]*)`")
    private val LINK = Regex("\\[([^\\]\n]*)\\]\\([^)\n]*\\)")
    private val STRONG = Regex("\\*\\*(.+?)\\*\\*|__(.+?)__|~~(.+?)~~")
    private val ITALIC = Regex("(^|[^\\w*])\\*([^\\s*][^*\n]*?)\\*")
    private val LEAD = Regex("^[-*•>#\\s]+|^\\d+[.)、]\\s*")

    /** [text] without its Markdown: a code block offers nothing, the rest keeps its words alone. */
    private fun plain(text: String): String = text
        .replace(FENCE, "\n")
        .replace(CODE) { it.groupValues[1] }
        .replace(LINK) { it.groupValues[1] }
        .replace(STRONG) { m -> m.groupValues.drop(1).first { it.isNotEmpty() } }
        .replace(ITALIC) { it.groupValues[1] + it.groupValues[2] }

    /** The sentences of [text]; one that asks keeps its "?". */
    private fun sentences(text: String): Sequence<String> = sequence {
        val cur = StringBuilder()
        for ((i, ch) in text.withIndex()) {
            val ends = when (ch) {
                '\n', '。', '！', '？', '!' -> true
                // "?a=1", "README.md" and "0.4.1444" go on: only a space (or the end) after it ends an English sentence.
                '?', '.' -> i == text.lastIndex || text[i + 1].isWhitespace() || text[i + 1] in ")]\"'”’」"
                else -> false
            }
            if (ends) {
                if (ch == '?' || ch == '？') cur.append('?')
                yield(cur.toString())
                cur.clear()
            } else {
                cur.append(ch)
            }
        }
        yield(cur.toString())
    }.map { it.trim().replace(LEAD, "") }.filter { it.isNotEmpty() }

    private fun offer(sentence: String): String? {
        val zh = chinese(sentence)
        return if (zh != null) zh.ifEmpty { null } else english(sentence)
    }

    /** Longest first: what follows is the offer. */
    private val ZH_OPENERS = listOf("需要的话我可以", "如果需要我可以", "我也可以", "我还可以", "我可以再", "要不要我", "需要我", "我可以", "要我", "要不要")

    /** These offer only in a question: "要不要" alone is as often "要不要紧". */
    private val ZH_ASK_ONLY = setOf("要不要我", "需要我", "要我", "要不要")

    /** An opener starts a clause after these too ("你愿意的话我可以…"). */
    private val ZH_AFTER = listOf("的话", "愿意", "如果", "要是", "另外", "然后", "接下来", "下一步", "此外", "或者", "所以", "现在", "之后", "你")
    private val ZH_LEADS = listOf("再帮你", "帮你", "顺手", "顺便", "再", "直接", "接着", "继续")
    private val ZH_NOT_OFFERS = listOf("确认", "肯定", "保证", "看到", "看出", "想到", "推测", "判断", "说明", "告诉你", "理解", "说")
    private val ZH_TAIL_PARTICLE = Regex("(吗|呢|吧|嘛)?\\??$")
    private val ZH_TAIL_CLAUSE = Regex("[，,]\\s*(你看|你觉得|要不要|如何|怎么样|可以吗|好吗).*$")

    /** null: no Chinese opener in the sentence. Empty: one that offers nothing, so it isn't read as English either. */
    private fun chinese(sentence: String): String? {
        val asks = sentence.endsWith("?")
        for (i in sentence.indices) for (opener in ZH_OPENERS) {
            if (!sentence.startsWith(opener, i) || !startsClause(sentence.substring(0, i))) continue
            var rest = sentence.substring(i + opener.length)
            // "需要我们手动处理" is no offer.
            if (rest.startsWith("们") || (opener in ZH_ASK_ONLY && !asks)) continue
            ZH_LEADS.firstOrNull { rest.startsWith(it) && rest.length > it.length + 3 }?.let { rest = rest.removePrefix(it) }
            // "我可以确认…" reports.
            if (ZH_NOT_OFFERS.any { rest.startsWith(it) }) return ""
            return tidy(rest.replace(ZH_TAIL_PARTICLE, "").replace(ZH_TAIL_CLAUSE, ""), 2).orEmpty()
        }
        return null
    }

    private fun startsClause(before: String): Boolean =
        before.isEmpty() || before.last() in "，,：:；;、（( " || ZH_AFTER.any { before.endsWith(it) }

    private val EN_OPENERS = listOf(
        "would you like me to ", "do you want me to ", "let me know if you'd like me to ", "let me know if you want me to ",
        "if you'd like, i can ", "if you want, i can ", "if you like, i can ", "want me to ", "should i ", "shall i ",
        "i can also ", "i could also ", "i can ", "i could ",
    )

    /** These offer only where a clause starts: "This means I can drop it" offers nothing. */
    private val EN_CLAUSE_ONLY = setOf("i can also ", "i could also ", "i can ", "i could ")
    private val EN_NOT_OFFERS = listOf("confirm", "see ", "tell ", "say ", "understand", "not ", "only ", "think", "imagine", "guess", "also see")
    private val EN_TAIL_ASK = Regex("\\s*\\??$")
    private val EN_TAIL_SOFTENER = Regex("(?i)\\s+(if you (like|want|'d like)|too|as well|next|for you|instead)\\s*$")
    private val EN_TAIL_LET_ME_KNOW = Regex("(?i)\\s*[,—–-]\\s*(just )?let me know.*$")

    private fun english(sentence: String): String? {
        // One character for one, so a place in it is the same place in the sentence.
        val lower = String(CharArray(sentence.length) { if (sentence[it] == '’') '\'' else sentence[it].lowercaseChar() })
        for (opener in EN_OPENERS) {
            var at = lower.indexOf(opener)
            while (at >= 0) {
                val before = lower.substring(0, at).trimEnd()
                val starts = when {
                    at == 0 -> true
                    opener in EN_CLAUSE_ONLY -> before.isEmpty() || before.last() in ",;:(—–"
                    else -> lower[at - 1] in " ,("
                }
                if (starts) {
                    val rest = sentence.substring(at + opener.length)
                    if (EN_NOT_OFFERS.any { rest.lowercase().startsWith(it) }) return null
                    return tidy(rest.replace(EN_TAIL_ASK, "").replace(EN_TAIL_SOFTENER, "").replace(EN_TAIL_LET_ME_KNOW, ""), 4)
                        ?.replaceFirstChar { it.uppercaseChar() }
                }
                at = lower.indexOf(opener, at + 1)
            }
        }
        return null
    }

    private fun tidy(s: String, min: Int): String? =
        s.trim { it.isWhitespace() || it in "，,：:；;" }.takeIf { it.length in min..120 }
}
