package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.api.AgentStatus
import com.makefunstuff.herdr.core.api.ApiClient
import com.makefunstuff.herdr.core.api.HerdrApi
import com.makefunstuff.herdr.core.chat.AgentInput
import com.makefunstuff.herdr.core.chat.AgentRewind
import com.makefunstuff.herdr.core.chat.ClassicAgentPort
import com.makefunstuff.herdr.core.ssh.Duplex
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.InputStream
import java.io.OutputStream
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rewinds real agents. Runs only when HERDR_LIVE_REWIND_SOCKET is the socket of a throwaway herdr
 * session whose agents (claude, codex, agy: any of them, new and at rest) may be talked to; each is
 * asked for three words. Without it the test is reported as skipped.
 * ```
 * herdr --session rewindtest server &
 * herdr --session rewindtest workspace create --cwd "$DIR" --label c
 * herdr --session rewindtest agent start c --kind claude --pane w1:p1 -- --model haiku
 * HERDR_LIVE_REWIND_SOCKET=~/.config/herdr/sessions/rewindtest/herdr.sock ./gradlew -p core test --tests '*LiveRewindTest'
 * ```
 */
class LiveRewindTest {
    private val socket = System.getenv("HERDR_LIVE_REWIND_SOCKET")

    private fun open(): Duplex {
        val ch = SocketChannel.open(UnixDomainSocketAddress.of(socket!!))
        return object : Duplex {
            override val input: InputStream = Channels.newInputStream(ch)
            override val output: OutputStream = Channels.newOutputStream(ch)
            override fun close() = ch.close()
        }
    }

    @Test
    fun goesBackInEachAgent() {
        assumeTrue(socket != null, "set HERDR_LIVE_REWIND_SOCKET to run")
        runBlocking {
            val api = HerdrApi(ApiClient { open() })
            val port = ClassicAgentPort(api)
            val agents = api.snapshot().agents
            assertTrue(agents.isNotEmpty())
            agents.map { a ->
                async {
                    val pane = a.paneId
                    suspend fun say(text: String) {
                        AgentInput.send(port, pane, text, named = true, blocked = false)
                        delay(2_500)
                        repeat(60) { if (port.status(pane).let { it == AgentStatus.Idle || it == AgentStatus.Done }) return; delay(500) }
                    }
                    val asked = listOf("one", "two", "three").map { "Reply with only the word $it, whatever else you may think of saying about this rather long request" }
                    asked.forEach { say(it) }
                    delay(1_000)
                    println("ZZ ${a.agent} before:\n" + port.read(pane, 60, true).lines().filter { it.isNotBlank() }.takeLast(12).joinToString("\n"))
                    val done = runCatching { AgentRewind.run(port, pane, a.agent!!, asked, 1, code = true, named = true) }
                    val screen = port.read(pane, 60, true)
                    println("ZZ ${a.agent} $done\n" + screen.lines().filter { it.isNotBlank() }.takeLast(12).joinToString("\n"))
                    assertEquals(AgentRewind.Done(codeToo = false, cleared = true), done.getOrThrow(), a.agent)
                    say("Reply with only the word four")
                    val after = port.read(pane, 60, true)
                    println("ZZ ${a.agent} after:\n" + after.lines().filter { it.isNotBlank() }.takeLast(12).joinToString("\n"))
                    assertTrue("word four" in after && "word one" in after && "word two" !in after && "word three" !in after, a.agent)
                }
            }.awaitAll()
        }
    }
}
