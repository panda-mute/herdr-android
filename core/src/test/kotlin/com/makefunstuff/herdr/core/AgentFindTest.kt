package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.chat.AgentFind
import com.makefunstuff.herdr.core.chat.AgentFind.Hit
import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.ChatTurns
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AgentFindTest {
    private val turns = ChatTurns.of(
        listOf(
            ChatItem.User("u1", "The upload test is flaky"),
            ChatItem.Agent("n1", "Looking at the Upload code."),
            ChatItem.Tool("t1", "Bash", "gradle test --tests UploadTest\nsecond line", output = "upload failed"),
            ChatItem.Reasoning("r1", "upload again"),
            ChatItem.Agent("a1", "The **upload** `retry` was missing.\n\n| File | Why |\n|---|---|\n| Net.kt | café |"),
            ChatItem.User("u2", "@/home/me/upload.png what is this?"),
            ChatItem.Agent("a2", "A picture."),
        ),
        emptyList(),
    )

    private fun ids(query: String) = AgentFind.hits(turns, query).map { it.id }

    @Test
    fun findsMessagesAndCallsOldestFirstAndSaysWhatIsFolded() {
        assertEquals(
            listOf(Hit("u1", "u1", false), Hit("n1", "u1", true), Hit("t1", "u1", true), Hit("a1", "u1", false)),
            AgentFind.hits(turns, " UPLOAD "),
        )
        assertEquals(emptyList(), ids("  "))
        assertEquals(emptyList(), ids("nowhere"))
    }

    @Test
    fun readsTheWordsShownNotTheMarkdown() {
        // Bold and code are only marks: the words run on.
        assertEquals(listOf("a1"), ids("the upload retry was"))
        assertEquals(emptyList(), ids("**"))
        assertEquals(listOf("a1"), ids("net.kt"))
        // Output, a call's further lines and a shown picture's path aren't searched.
        assertEquals(emptyList(), ids("upload failed"))
        assertEquals(emptyList(), ids("second line"))
        assertEquals(emptyList(), ids("upload.png"))
    }

    @Test
    fun accentsQuotesAndFullWidthDontMatter() {
        assertEquals(listOf("a1"), ids("CAFE"))
        assertEquals(listOf(0..4), AgentFind.ranges("don’t", "don't"))
        assertEquals(listOf(2..4), AgentFind.ranges("用 ＡＰＩ 调", "api"))
        assertEquals(listOf(1..2), AgentFind.ranges("改终端吧", "终端"))
    }

    @Test
    fun rangesAreInOrderAndDontOverlap() {
        assertEquals(listOf(0..1, 2..3), AgentFind.ranges("aaaaa", "aa"))
        assertEquals(emptyList(), AgentFind.ranges("a", "aa"))
        assertEquals(emptyList(), AgentFind.ranges("abc", ""))
        val s = "İstanbul İstanbul"
        assertEquals(s.length, AgentFind.fold(s).length)
        assertEquals(listOf("İstanbul", "İstanbul"), AgentFind.ranges(s, "istanbul").map { s.substring(it) })
    }

    @Test
    fun aChangedMessageIsReadAgainAndACallerCanStop() {
        val reader = AgentFind.Reader()
        fun turn(text: String) = ChatTurns.of(listOf(ChatItem.Agent("a", text)), emptyList())
        assertEquals(1, AgentFind.hits(turn("first words"), "first", reader).size)
        assertEquals(0, AgentFind.hits(turn("other words"), "first", reader).size)
        assertFailsWith<IllegalStateException> { AgentFind.hits(turns, "upload") { error("stop") } }
    }
}
