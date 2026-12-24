package com.makefunstuff.herdr.data

import com.makefunstuff.herdr.core.api.AgentInfo
import com.makefunstuff.herdr.core.api.AgentStatus
import com.makefunstuff.herdr.core.chat.AgentPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AutoApproveTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun close() = scope.cancel()

    private fun asks(command: String) =
        "${"─".repeat(80)}\n Bash command\n\n   $command\n\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\n\n Esc to cancel"

    /** One machine with one agent, which asks [questions] one after another. */
    private inner class Machine(vararg questions: String) : AutoApprove.Link, AgentPort {
        @Volatile var questions = questions.toList()
        @Volatile var terminal = "t1"
        @Volatile var presses = 0
        @Volatile var gone = false
        @Volatile var connected = 0
        val file = Files.createTempDirectory("auto").toFile().resolve("auto.json")
        @Volatile var time = 1_000L
        fun agent() = AgentInfo(terminalId = terminal, agent = "claude", agentStatusRaw = if (questions.isEmpty()) "working" else "blocked", workspaceId = "w1", tabId = "w1:t1", paneId = "p1")
        fun auto() = AutoApprove(scope, file, { _, block -> connected++; try { block(this) } finally { connected-- } }, clock = { time })
        override val valid = true
        override val agents get() = if (gone) emptyList() else listOf(agent())
        override suspend fun port(paneId: String) = this
        override suspend fun changed(ms: Long) = delay(20)
        override fun refresh() {}
        override suspend fun read(paneId: String, lines: Int, visible: Boolean, ansi: Boolean) = questions.firstOrNull()?.let(::asks).orEmpty()
        override suspend fun status(paneId: String) = if (questions.isEmpty()) AgentStatus.Working else AgentStatus.Blocked
        override suspend fun keys(paneId: String, keys: List<String>, named: Boolean) { presses++; questions = questions.drop(1) }
        override suspend fun type(paneId: String, text: String) = error("types nothing")
        override suspend fun prompt(paneId: String, text: String) = error("sends nothing")
    }

    private fun until(what: String, check: () -> Boolean) = runBlocking {
        runCatching { withTimeout(10_000) { while (!check()) delay(10) } }.onFailure { throw AssertionError("never: $what") }
    }

    @Test fun itAnswersThePlainOnesAndLeavesTheRest() {
        val m = Machine("npm test", "npm run lint", "git push")
        val auto = m.auto()
        auto.setOn(true)
        auto.start("m1", m.agent(), "api", everything = false, minutes = 30)
        until("the push left") { auto.grants.value["m1/p1"]?.leaves == "pushes" }
        assertEquals(2, m.presses)
        assertEquals(2, auto.grants.value.getValue("m1/p1").approved)
        assertEquals(listOf("npm run lint", "npm test"), auto.state.value.log.map { it.what })
        // The list is kept, the agents aren't: a new process answers nothing.
        val again = m.auto()
        assertTrue(again.state.value.on)
        assertEquals(2, again.state.value.log.size)
        assertTrue(again.grants.value.isEmpty())
    }

    @Test fun withTheModeOffNothingStarts() {
        val m = Machine("npm test")
        val auto = m.auto()
        auto.start("m1", m.agent(), "api", everything = false, minutes = 30)
        assertTrue(auto.grants.value.isEmpty())
        assertEquals(0, m.connected)
    }

    @Test fun itEndsWithItsTimeItsAgentAndTheMode() {
        for ((what, end) in listOf<Pair<String, (Machine, AutoApprove) -> Unit>>(
            "time" to { m, _ -> m.time += 30 * 60_000L },
            "agent gone" to { m, _ -> m.gone = true },
            "another agent in the pane" to { m, _ -> m.terminal = "t2" },
            "stop" to { _, a -> a.stop("m1/p1") },
            "mode off" to { _, a -> a.setOn(false) },
        )) {
            val m = Machine()
            val auto = m.auto()
            auto.setOn(true)
            auto.start("m1", m.agent(), "api", everything = true, minutes = 30)
            until("connected") { m.connected == 1 }
            end(m, auto)
            until("$what ends it") { auto.grants.value.isEmpty() && m.connected == 0 }
            m.questions = listOf("npm test")
            Thread.sleep(100)
            assertEquals(what, 0, m.presses)
        }
    }

    @Test fun settingItAgainReplacesItAndTheOldOneEnding() {
        val m = Machine()
        val auto = m.auto()
        auto.setOn(true)
        auto.start("m1", m.agent(), "api", everything = true, minutes = 30)
        until("connected") { m.connected == 1 }
        auto.start("m1", m.agent(), "api", everything = false, minutes = 60)
        Thread.sleep(200)
        assertEquals(1, m.connected)
        assertFalse(auto.grants.value.getValue("m1/p1").everything)
        assertEquals("1 h left", auto.grants.value.getValue("m1/p1").left(m.time))
        assertEquals("29 min left", auto.grants.value.getValue("m1/p1").copy(until = m.time + 28 * 60_000 + 1).left(m.time))
    }
}
