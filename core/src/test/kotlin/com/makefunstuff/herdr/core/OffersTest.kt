package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.ChatTurns
import com.makefunstuff.herdr.core.chat.Offers
import kotlin.test.Test
import kotlin.test.assertEquals

/** Many of the sentences are Alma's own test cases (AgentRepliesTest.kt, MIT). */
class OffersTest {
    private fun none(text: String) = assertEquals(emptyList(), Offers.of(text), text)

    @Test
    fun englishOffersAreTurnedRound() {
        assertEquals(listOf("Push it", "Open a pull request"), Offers.of("Fixed the flaky test. Want me to push it? I can also open a pull request if you like."))
        assertEquals(listOf("Bump the version to 0.4.1446 and tag it"), Offers.of("Should I bump the version to 0.4.1446 and tag it?"))
        assertEquals(listOf("Merge it"), Offers.of("If that looks right, I can merge it."))
        assertEquals(listOf("Push it"), Offers.of("All green. Let me know if you’d like me to push it."))
    }

    @Test
    fun chineseOffersAreTurnedRound() {
        assertEquals(listOf("把 Android 也改掉"), Offers.of("改好了。要不要我顺便把 Android 也改掉？"))
        assertEquals(listOf("跑一遍完整的 UI 测试"), Offers.of("需要我再跑一遍完整的 UI 测试吗？"))
        assertEquals(listOf("提交这个改动"), Offers.of("我可以提交这个改动，要不要？"))
        assertEquals(listOf("把旧接口也删掉"), Offers.of("你愿意的话我可以把旧接口也删掉。"))
    }

    @Test
    fun aDotInsideANameEndsNoSentence() {
        assertEquals(listOf("Update README.md and docs/GUIDE.md"), Offers.of("Done. Want me to update `README.md` and docs/GUIDE.md?"))
        assertEquals(listOf("把 README.md 也更新"), Offers.of("要不要我把 README.md 也更新?"))
    }

    @Test
    fun reportsAndPlainWordsOfferNothing() {
        for (t in listOf(
            "我可以确认这个问题已经修好了。", "这一步不需要我们手动处理，重启后会自动生效。", "需要我们自己配置证书。", "要不要改由你决定。",
            "从日志里我可以看出问题在缓存。", "I can confirm the build passes.", "I can't reproduce it.", "I could not reproduce it.",
            "This means I can drop the old cache.", "I could only find one caller.", "All done.", "",
        )) none(t)
    }

    @Test
    fun codeOffersNothingAndMarkdownIsDropped() {
        none("Run it:\n```\nif ok? { I can do it }\n```\nThat's all.")
        none("Still writing:\n```\nWant me to push it?")
        assertEquals(
            listOf("Update the README and bump the version to 1.0 1.1"),
            Offers.of("Want me to update the [README](https://x.dev/r) and *bump* the __version__ to ~~1.0~~ 1.1?"),
        )
        assertEquals(listOf("Rename snake_case_name"), Offers.of("- I can rename snake_case_name for you."))
    }

    @Test
    fun atMostThreeEachOnce() {
        assertEquals(listOf("加测试", "改文档", "发版"), Offers.of("我可以加测试。我可以加测试。我可以改文档。我可以发版。我可以回复用户。"))
    }

    @Test
    fun onlyTheLastTurnsAnswerOffers() {
        val asked = listOf(ChatItem.User("u1", "Fix it"), ChatItem.Agent("a1", "Fixed. Want me to push it?"))
        fun of(items: List<ChatItem>) = Offers.of(ChatTurns.of(items, emptyList()))
        assertEquals(listOf("Push it"), of(asked))
        // You wrote since, or it went on to do something: the offer is behind you.
        assertEquals(emptyList(), of(asked + ChatItem.User("u2", "Yes")))
        assertEquals(emptyList(), of(asked + ChatItem.Tool("t1", "Bash", "git push")))
        assertEquals(emptyList(), of(emptyList()))
    }
}
