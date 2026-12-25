package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.chat.*
import com.makefunstuff.herdr.core.activity.ActivityLog
import com.makefunstuff.herdr.core.api.AgentSessionRef
import java.nio.file.Files
import kotlin.test.*

class AgyTest {
    private fun lines() = javaClass.getResource("/agy/transcript.jsonl")!!.readText().lines()
    @Test fun messagesToolsAndTimelineMatch() {
        val t = Transcript.forAgent("agy")!!
        t.activity = ActivityLog.forAgent("agy")
        lines().forEach(t::feed)
        assertEquals("Check the build.", t.items().filterIsInstance<ChatItem.User>().single().text)
        val tool = t.items().filterIsInstance<ChatItem.Tool>().single()
        assertEquals("Run project tests", tool.summary)
        assertEquals(ToolState.Done, tool.state)
        assertTrue(tool.output!!.contains("BUILD SUCCESSFUL"))
        assertTrue(t.items().none { it is ChatItem.Notice })
        assertEquals("The build passed. No changes were needed.", t.items().filterIsInstance<ChatItem.Agent>().single().text)
        assertEquals(1, ChatTurns.of(t.items(), t.activity!!.turns()).single().counts.commands)
        assertEquals(3000, ChatTurns.of(t.items(), t.activity!!.turns()).single().took)
    }
    @Test fun failedCommandAndRunningPlannerAreNotSuccessfulEdits() {
        val t = AgyTranscript()
        lines().take(2).forEach(t::feed)
        assertEquals(ToolState.Running, t.items().filterIsInstance<ChatItem.Tool>().single().state)
        t.feed(lines()[2].replace("code 0", "code 1"))
        assertEquals(ToolState.Failed, t.items().filterIsInstance<ChatItem.Tool>().single().state)
    }
    @Test fun pathSummariesAndTurnBoundariesAreAccurate() {
        val t = AgyTranscript()
        val act = com.makefunstuff.herdr.core.activity.AgyActivity()
        t.activity = act
        t.feed("""{"step_index":0,"type":"USER_INPUT","source":"USER_EXPLICIT","created_at":"2026-12-10T10:00:00Z","content":"Read and edit"}""")
        t.feed("""{"step_index":1,"type":"PLANNER_RESPONSE","created_at":"2026-12-10T10:00:01Z","tool_calls":[{"name":"read_file","args":{"Path":"/tmp/a.kt"}},{"name":"edit_file","args":{"Path":"/tmp/b.kt"}}]}""")
        t.feed("""{"step_index":2,"type":"USER_INPUT","source":"USER_EXPLICIT","created_at":"2026-12-10T10:00:02Z","content":"Next turn"}""")
        t.feed("""{"step_index":3,"type":"GENERIC","status":"DONE","created_at":"2026-12-10T10:00:03Z","content":"Standalone notice"}""")
        val tools = t.items().filterIsInstance<ChatItem.Tool>()
        assertEquals(listOf("/tmp/a.kt", "/tmp/b.kt"), tools.map { it.summary })
        // The turn moved on without their results: nothing runs any more.
        assertTrue(tools.all { it.state == ToolState.Done })
        assertEquals(listOf("Standalone notice"), t.items().filterIsInstance<ChatItem.Notice>().map { it.text })
        val firstTurn = ChatTurns.of(t.items(), act.turns()).first()
        assertEquals(1, firstTurn.counts.reads)
        assertEquals(1, firstTurn.counts.edits)
    }
    @Test fun resolvesClassicPaneUsingOnlyItsOwnProcessLog() {
        if (!java.io.File("/proc/self/comm").exists()) return
        val home = Files.createTempDirectory("agy-pane").toFile()
        val base = home.resolve(".gemini/antigravity-cli")
        val log = base.resolve("log/cli-test.log").apply { parentFile.mkdirs(); writeText("cascade_id:abc-123 other=value\n") }
        val file = base.resolve("brain/abc-123/.system_generated/logs/transcript.jsonl").apply { parentFile.mkdirs(); writeText(lines().first()+"\n") }
        val agent = ProcessBuilder("python3", "-c", "import ctypes,time; ctypes.CDLL(None).prctl(15,b'agy',0,0,0); time.sleep(30)")
            .redirectOutput(log).also { it.environment()["HERDR_PANE_ID"] = "test-agy-pane" }.start()
        try {
            log.writeText("GetConversationDetail: found conversation unrelated\nResuming conversation abc-123\nStreaming conversation abc-123\nGetConversationDetail: found conversation unrelated\n")
            Thread.sleep(150)
            val p = ProcessBuilder("sh", "-c", TranscriptFollower.command(AgentSessionRef("agy","pane","test-agy-pane")))
                .also { it.environment()["HOME"] = home.path }.start()
            try { assertTrue(p.inputStream.bufferedReader().readLine().endsWith(file.path)) }
            finally { p.outputStream.close(); p.waitFor(5,java.util.concurrent.TimeUnit.SECONDS); p.destroyForcibly() }
        } finally { agent.destroyForcibly(); agent.waitFor(); home.deleteRecursively() }
    }

    @Test fun findsSessionByIdWithoutReadingOtherConversations() {
        val home = Files.createTempDirectory("agy-reader").toFile()
        val file = home.resolve(".gemini/antigravity-cli/brain/test-id/.system_generated/logs/transcript.jsonl")
        file.parentFile.mkdirs(); file.writeText(lines().joinToString("\n"))
        val p = ProcessBuilder("sh", "-c", TranscriptFollower.command(AgentSessionRef("agy","id","test-id"))).also { it.environment()["HOME"] = home.path }.start()
        try {
            val reader = p.inputStream.bufferedReader()
            assertTrue(reader.readLine().endsWith(file.path))
            assertEquals(lines().first(), reader.readLine())
        } finally { p.outputStream.close(); p.waitFor(5,java.util.concurrent.TimeUnit.SECONDS); p.destroyForcibly();home.deleteRecursively() }
    }

    /** `transcript.jsonl` has the middle of long replies cut out, `transcript_full.jsonl` beside it has them whole. */
    @Test fun readsTheTranscriptWithWholeReplies() {
        val home = Files.createTempDirectory("agy-full").toFile()
        val logs = home.resolve(".gemini/antigravity-cli/brain/test-id/.system_generated/logs").apply { mkdirs() }
        val short = logs.resolve("transcript.jsonl").apply { writeText("short\n") }
        val full = logs.resolve("transcript_full.jsonl").apply { writeText("whole\n") }
        try {
            for (ref in listOf(AgentSessionRef("agy", "id", "test-id"), AgentSessionRef("agy", "path", short.path))) {
                val p = ProcessBuilder("sh", "-c", TranscriptFollower.command(ref)).also { it.environment()["HOME"] = home.path }.start()
                try {
                    val reader = p.inputStream.bufferedReader()
                    assertTrue(reader.readLine().endsWith(full.path))
                    assertEquals("whole", reader.readLine())
                } finally { p.outputStream.close(); p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); p.destroyForcibly() }
            }
        } finally { home.deleteRecursively() }
    }
}
