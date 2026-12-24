package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.api.AgentSessionRef
import com.makefunstuff.herdr.core.chat.*
import kotlin.test.*
import java.io.File

class TranscriptPagesTest {
    private fun run(command: String, home: File) = ProcessBuilder("sh", "-c", command).also { it.environment()["CODEX_HOME"] = home.path }.start()

    private fun lines(p: TranscriptPages.Page) = p.lines.map { it.at to it.text }

    @Test fun linesComeWholeAcrossRolloutsAndThenAsTheyAreWritten() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val files = File(dir, "sessions").apply { mkdirs() }
        File(files, "rollout-1-id.jsonl").writeText("one甲\nold") // 7 + 3 bytes, no last newline
        val live = File(files, "rollout-2-id_resumed.jsonl").apply { writeText("new乙\nlast\nhal") }
        // A page of a byte is one line: the last whole one; the half-written one comes with the rest of it.
        val follow = run(TranscriptPages.openCommand(AgentSessionRef("codex", "id", "id"), 1), dir)
        try {
            val r = follow.inputStream.bufferedReader()
            val token = r.readLine()
            assertEquals(listOf("18", "18 last", "@@live"), List(3) { r.readLine() })
            val picture = "A".repeat(200_000)
            live.appendText("f\n{\"data\":\"$picture==\"}\n")
            assertEquals(listOf("23 half", "28 {\"data\":\"${picture.take(6000)}\"}"), List(2) { r.readLine() })
            fun page(end: Long, amount: Int) = run(TranscriptPages.pageCommand(token, end, amount), dir).let { p -> TranscriptPages.page(p.inputStream).also { assertEquals(0, p.waitFor()) } }
            val before = page(18, 1)
            assertEquals(11L to listOf(11L to "new乙"), before.start to lines(before))
            val rest = page(before.start, 1000)
            assertEquals(0L to listOf(0L to "one甲", 7L to "old"), rest.start to lines(rest))
            // The file was replaced: no page made of two different ones.
            live.delete(); live.writeText("other file\n")
            assertFailsWith<java.io.IOException> { page(18, 1) }
        } finally {
            val children = follow.descendants().toList()
            assertTrue(children.isNotEmpty())
            follow.outputStream.close()
            assertTrue(follow.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
            children.forEach { child -> if (child.isAlive) child.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS) }
            dir.deleteRecursively()
        }
    }

    @Test fun codexGoingOnInANewFileEndsTheRead() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val day = File(dir, "sessions/2026/12/25").apply { mkdirs() }
        val id = "01a2aa1d-65c5-7322-979d-cf5197289738"
        val first = File(day, "rollout-2026-12-25T06-13-03-$id.jsonl").apply { writeText("{\"a\":1}\n") }
        val follow = run(TranscriptPages.openCommand(AgentSessionRef("codex", "id", id), TranscriptPages.PAGE), dir)
        try {
            val r = follow.inputStream.bufferedReader()
            assertEquals("0 {\"a\":1}", List(4) { r.readLine() }[2])
            // Another session's file is no reason to stop.
            File(day, "rollout-2026-12-25T06-13-40-${id.reversed()}.jsonl").writeText("{}\n")
            Thread.sleep(2_500)
            first.appendText("{\"b\":2}\n")
            assertEquals("8 {\"b\":2}", r.readLine())
            File(day, "rollout-2026-12-25T06-13-44-${id}_01a2aa1e-0744-7472-8963-8a758d301491.jsonl").writeText("{\"c\":3}\n")
            val end = java.util.concurrent.CompletableFuture.supplyAsync { r.readLine() }
            assertEquals("@@moved", end.get(10, java.util.concurrent.TimeUnit.SECONDS))
            val again = run(TranscriptPages.openCommand(AgentSessionRef("codex", "id", id), TranscriptPages.PAGE), dir)
            assertEquals(listOf("0 {\"a\":1}", "8 {\"b\":2}", "16 {\"c\":3}"), again.inputStream.bufferedReader().let { b -> List(5) { b.readLine() } }.drop(2))
            again.outputStream.close()
        } finally {
            follow.outputStream.close()
            dir.deleteRecursively()
        }
    }

    @Test fun picturesDontFillAPage() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val picture = "iVBORw0KGgo" + "Ab1+/".repeat(260_000)
        val session = File(dir, "s.jsonl")
        fun said(i: Int) = """{"type":"assistant","uuid":"a$i","message":{"content":[{"type":"text","text":"Message $i"}]}}"""
        fun look(i: Int) = """{"type":"user","uuid":"r$i","message":{"content":[{"type":"tool_result","tool_use_id":"t$i","content":[{"type":"image","source":{"type":"base64","media_type":"image/png","data":"$picture"}}]}]}}"""
        session.writeText((1..12).joinToString("") { said(it) + "\n" + look(it) + "\n" })
        try {
            val follow = run(TranscriptPages.openCommand(AgentSessionRef("claude", "path", session.path), TranscriptPages.PAGE), dir)
            val r = follow.inputStream.bufferedReader()
            r.readLine()
            // 15 MB on the machine, all of it in the first page.
            assertEquals("0", r.readLine())
            val t = ClaudeTranscript()
            var sent = 0
            generateSequence { r.readLine() }.takeWhile { it != "@@live" }.forEach { sent += it.length; t.feed(it.substringAfter(' ')) }
            follow.outputStream.close()
            assertEquals((1..12).map { "Message $it" }, t.items().filterIsInstance<ChatItem.Agent>().map { it.text })
            assertTrue(sent < 12 * 7_000, "$sent")
        } finally { dir.deleteRecursively() }
    }

    private fun user(i: Int) = """{"type":"user","uuid":"u$i","message":{"role":"user","content":"ask $i"}}"""
    private val noise = """{"type":"progress"}"""

    @Test fun oneTapReadsOnUntilThereIsSomethingToRead() = kotlinx.coroutines.runBlocking {
        // Lines at 0, 1, 2…: only the first says anything.
        val all = listOf(user(1)) + List(4) { noise }
        val asked = mutableListOf<Long>()
        val page = TranscriptPages.earlier(5, ::ClaudeTranscript) { end ->
            asked += end
            TranscriptPages.Page(end - 1, listOf(TranscriptPages.Line(end - 1, all[(end - 1).toInt()])))
        }
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), asked)
        assertEquals(0L, page.start)
        assertEquals(all, page.lines.map { it.text })
        // Endless noise ends a tap after a few pages, keeping how far it got.
        val far = TranscriptPages.earlier(100, ::ClaudeTranscript) { end -> TranscriptPages.Page(end - 1, listOf(TranscriptPages.Line(end - 1, noise))) }
        assertEquals(94L to 6, far.start to far.lines.size)
    }

    @Test fun modelOutsideInitialPageIsReadWithoutChatHistory() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val file = File(dir, "rollout.jsonl")
        file.writeText("""{"type":"turn_context","payload":{"model":"old"}}
{"type":"turn_context","payload":{"model":"gpt-test","effort":"high"}}
""" + "x".repeat(600_000) + "\n")
        try {
            val tokenProcess = ProcessBuilder("python3", "-c", "import os,json,base64,sys; p=sys.argv[1]; s=os.stat(p); print(base64.urlsafe_b64encode(json.dumps([[p,s.st_dev,s.st_ino,s.st_size,0]]).encode()).decode())", file.path).start()
            val token = tokenProcess.inputStream.bufferedReader().readText().trim()
            assertEquals(0, tokenProcess.waitFor())
            val read = ProcessBuilder("sh", "-c", TranscriptPages.modelCommand(token)).start()
            val result = read.inputStream.bufferedReader().readText()
            assertEquals(0, read.waitFor())
            assertTrue(result.length < 300)
            val t = CodexTranscript().also { it.feed(result.trim()) }
            assertEquals("gpt-test", t.use?.model)
            assertEquals("high", t.use?.effort)
            assertTrue(t.items().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun anEarlierPageKeepsMessageIdsAndWhatCameLive() {
        fun line(at: Long, text: String) = TranscriptPages.Line(at, text)
        val asked = line(0, """{"type":"event_msg","payload":{"type":"user_message","message":"inspect"}}""")
        val call = line(80, """{"type":"response_item","payload":{"type":"function_call","call_id":"tool","name":"exec_command","arguments":"{}"}}""")
        val live = line(200, """{"type":"event_msg","payload":{"type":"user_message","message":"next"}}""")
        val w = TranscriptPages.Window("test", 80, ::CodexTranscript)
        w.append(listOf(call)); w.append(listOf(live))
        assertEquals(listOf("u@200"), w.transcript.items().filterIsInstance<ChatItem.User>().map { it.id })
        w.prepend(TranscriptPages.Page(0, listOf(asked)))
        assertEquals(0L, w.start)
        val whole = CodexTranscript().also { t -> listOf(asked, call, live).forEach { t.feed(it.text, it.at) } }
        assertEquals(whole.items(), w.transcript.items())
        assertEquals(listOf("u@0", "u@200"), w.transcript.items().filterIsInstance<ChatItem.User>().map { it.id })
    }

    @Test fun aWindowThatHoldsTooMuchStopsReadingBack() {
        val w = TranscriptPages.Window("test", 10, ::ClaudeTranscript)
        val big = "{" + "x".repeat(3_900_000)
        repeat(9) { w.append(listOf(TranscriptPages.Line(10L + it, big))) }
        assertTrue(w.capped)
    }
}
