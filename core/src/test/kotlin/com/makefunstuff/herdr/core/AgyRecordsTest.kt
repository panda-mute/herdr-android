package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.activity.AgyActivity
import com.makefunstuff.herdr.core.activity.StepKind
import com.makefunstuff.herdr.core.activity.StepState
import com.makefunstuff.herdr.core.chat.AgyTranscript
import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.ChatTurns
import com.makefunstuff.herdr.core.chat.ToolState
import com.makefunstuff.herdr.core.code.FileChange
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** agy's records as it writes them: calls answered by position, arguments as JSON in strings, steps taken back. */
class AgyRecordsTest {
    private val activity = AgyActivity()
    private val t = AgyTranscript().also { it.activity = activity }
    private var offset = 0L

    private fun time(second: Int) = "2026-12-20T10:00:%02dZ".format(second)

    private fun feed(index: Int, type: String, second: Int = index, status: String = "DONE", more: Map<String, Any> = emptyMap()) {
        val line = buildJsonObject {
            put("step_index", index); put("type", type); put("status", status); put("created_at", time(second))
            put("source", if (type == "USER_INPUT") "USER_EXPLICIT" else "MODEL")
            for ((k, v) in more) when (v) { is String -> put(k, v); is Int -> put(k, v); is kotlinx.serialization.json.JsonElement -> put(k, v) }
        }.toString()
        t.feed(line, offset)
        offset += line.length + 1
    }

    private fun user(index: Int, text: String) = feed(index, "USER_INPUT", more = mapOf("content" to "<USER_REQUEST>$text</USER_REQUEST>"))

    /** Each argument as agy writes it: JSON, in a string. */
    private fun call(name: String, vararg args: Pair<String, String>): JsonObject = buildJsonObject {
        put("name", name)
        put("args", JsonObject(args.associate { (k, v) -> k to JsonPrimitive(v) }))
    }
    private fun q(text: String) = JsonPrimitive(text).toString()

    private fun plan(index: Int, vararg calls: JsonObject, say: String = "", status: String = "DONE") = feed(
        index, "PLANNER_RESPONSE", status = status,
        more = mapOf("content" to say, "tool_calls" to buildJsonArray { calls.forEach(::add) }),
    )

    private fun result(index: Int, text: String, status: String = "DONE", exit: Int? = null) = feed(
        index, "GENERIC", status = status,
        more = buildMap { put("content", text); exit?.let { put("exit_code", it) } },
    )

    private val tools get() = t.items().filterIsInstance<ChatItem.Tool>()
    private val notices get() = t.items().filterIsInstance<ChatItem.Notice>().map { it.text }
    private val steps get() = activity.turns().flatMap { it.steps }

    @Test
    fun callsMadeTogetherEachGetTheirOwnResult() {
        user(0, "Look around")
        plan(1, call("read_file", "Path" to q("/w/a.kt")), call("read_file", "Path" to q("/w/b.kt")), call("run_command", "CommandLine" to q("false")))
        assertTrue(tools.all { it.state == ToolState.Running })
        result(2, "first")
        assertEquals(listOf(ToolState.Done, ToolState.Running, ToolState.Running), tools.map { it.state })
        result(3, "second")
        result(4, "Command exited with code 1.", exit = 1)
        assertEquals(listOf<String?>("first", "second", "Command exited with code 1."), tools.map { it.output })
        assertEquals(listOf(ToolState.Done, ToolState.Done, ToolState.Failed), tools.map { it.state })
        assertTrue(notices.isEmpty(), "a result is no notice: $notices")
        // The timeline tells the same, by the same ids.
        assertEquals(tools.map { it.id }, steps.map { it.id })
        assertEquals(listOf(StepState.Done, StepState.Done, StepState.Failed), steps.map { it.state })
        assertEquals(1, steps.last().exit)
        assertEquals(2, ChatTurns.of(t.items(), activity.turns()).single().counts.reads)
    }

    @Test
    fun aResultIsShownWithoutItsTimesWhichTimeTheStep() {
        user(0, "Build")
        plan(1, call("run_command", "CommandLine" to q("./gradlew test"), "toolSummary" to q("Run the tests"), "WaitMsBeforeAsync" to "5000"))
        result(2, "Created At: 2026-12-20T18:00:03+08:00\nCompleted At: 2026-12-20T18:00:41+08:00\nCommand exited with code 0.\r\n\r\nBUILD SUCCESSFUL in 38s", exit = 0)
        val tool = tools.single()
        assertEquals("Run the tests", tool.summary)
        assertEquals("./gradlew test", tool.input)
        assertEquals("Command exited with code 0.\n\nBUILD SUCCESSFUL in 38s", tool.output)
        val step = steps.single()
        assertEquals(StepKind.Test, step.kind)
        assertEquals("BUILD SUCCESSFUL in 38s", step.note)
        assertEquals(38_000L, step.took)
    }

    @Test
    fun aCommandLeftRunningInTheBackgroundIsNotWaitedFor() {
        user(0, "Serve")
        plan(1, call("run_command", "CommandLine" to q("npm run dev")))
        result(2, "Tool is running as a background task with task id: 7", status = "RUNNING")
        assertEquals(ToolState.Done, tools.single().state)
        assertEquals("in the background", steps.single().note)
    }

    @Test
    fun aStoppedTurnLeavesNothingRunning() {
        user(0, "Go")
        plan(1, call("run_command", "CommandLine" to q("sleep 100")), call("read_file", "Path" to q("/w/a.kt")))
        result(2, "", status = "CANCELED")
        assertEquals(ToolState.Failed, tools.first().state)
        user(3, "Something else")
        assertTrue(tools.none { it.state == ToolState.Running })
        assertTrue(steps.none { it.state == StepState.Running })
        plan(4, call("read_file", "Path" to q("/w/b.kt")), say = "I was", status = "CANCELED")
        assertEquals(2, tools.size, "a stopped planner's calls never run")
        assertEquals(listOf("Interrupted"), notices)
    }

    @Test
    fun errorsAndCompactionAreSaid() {
        user(0, "Go")
        feed(1, "ERROR_MESSAGE", more = mapOf("error" to "API error (attempt 1): EOF\nmore"))
        feed(2, "CHECKPOINT", more = mapOf("content" to "# Resuming from a compaction\nprivate"))
        feed(3, "PLANNER_RESPONSE", status = "ERROR", more = mapOf("error" to "stream reading error"))
        assertEquals(listOf("API error (attempt 1): EOF", "Conversation compacted", "stream reading error"), notices)
        assertEquals(listOf(true, false, true), steps.map { it.failed })
    }

    @Test
    fun aReplyHeldBackByTheFiltersIsSaidOnce() {
        val told = mapOf("error" to "A response attempt was blocked by content safety filters\nPlease provide a response that complies")
        user(0, "Go")
        feed(1, "PLANNER_RESPONSE", status = "ERROR", more = mapOf("error" to "response was blocked by content safety filters: This request was blocked by Gemini's filters."))
        feed(2, "ERROR_MESSAGE", more = told)
        plan(3, say = "Another way")
        val once = "Gemini's safety filters blocked this reply, so it can't be shown"
        assertEquals(listOf(once), notices)
        assertEquals("Another way", t.items().filterIsInstance<ChatItem.Agent>().single().text)
        // Without the reply it is about, as at the start of a page, it is still said.
        feed(4, "ERROR_MESSAGE", more = told)
        assertEquals(listOf(once, once), notices)
    }

    /** `transcript_full.jsonl` has the arguments as they are. */
    @Test
    fun plainArgumentsAreTakenAsTheyAre() {
        fun plain(name: String, args: JsonObject) = buildJsonObject { put("name", name); put("args", args) }
        user(0, "Edit")
        plan(
            1,
            plain("run_command", buildJsonObject { put("CommandLine", "\"/opt/my app/run\" --all"); put("WaitMsBeforeAsync", 500) }),
            plain("write_to_file", buildJsonObject { put("Path", "/w/a.json"); put("Content", "{\"a\":1}\n"); put("Overwrite", false) }),
            plain("search_web", buildJsonObject { put("query", "\"one\" OR \"two\"") }),
            plain("edit_file", buildJsonObject {
                put("Path", "/w/b.kt")
                put("Edits", buildJsonArray { add(buildJsonObject { put("Target", "x"); put("Replacement", "[1]\n[2]") }) })
            }),
        )
        assertEquals(listOf("\"/opt/my app/run\" --all", "/w/a.json", "\"one\" OR \"two\"", "/w/b.kt"), tools.map { it.summary })
        assertEquals(1 to 0, tools[1].diffs.single().let { it.added to it.removed })
        assertEquals(FileChange.Added, tools[1].diffs.single().change)
        assertEquals(2 to 1, tools[3].diffs.single().let { it.added to it.removed })
    }

    @Test
    fun goingBackTakesOutWhatCameAfter() {
        user(0, "First")
        plan(1, say = "Answer one")
        user(2, "Second")
        plan(3, call("read_file", "Path" to q("/w/a.kt")))
        result(4, "text")
        plan(5, say = "Answer two")
        val before = t.items().filterIsInstance<ChatItem.User>().last().id
        user(2, "Second")
        assertEquals(listOf("First", "Second"), t.items().filterIsInstance<ChatItem.User>().map { it.text })
        assertTrue(tools.isEmpty())
        assertFalse(t.items().last().id == before, "said again, it is another message")
        plan(3, call("read_file", "Path" to q("/w/b.kt")))
        result(4, "other")
        assertEquals("other", tools.single().output)
        val turns = activity.turns()
        assertEquals(listOf("First", "Second"), turns.map { it.prompt })
        assertEquals(listOf("/w/b.kt"), turns.last().steps.map { it.path })
        assertEquals(tools.single().id, turns.last().steps.single().id)
    }

    @Test
    fun aPageStartingAmongResultsShowsNoStrays() {
        result(40, "the end of a call on the page before")
        user(41, "Next")
        plan(42, say = "Done")
        assertTrue(notices.isEmpty())
        assertEquals(2, t.items().size)
    }

    @Test
    fun editsShowAsDiffs() {
        user(0, "Edit")
        plan(
            1,
            call("edit_file", "Path" to q("/w/a.kt"), "Target" to q("val a = 1\nval b = 2"), "Replacement" to q("val a = 3")),
            call("edit_file", "Path" to q("/w/b.kt"), "Edits" to """[{"Target":"x","Replacement":"y\nz"},{"Target":"p","Replacement":"q"}]"""),
            call("write_file", "Path" to q("/w/new.kt"), "Content" to q("one\ntwo\n"), "Overwrite" to "false"),
            call("write_file", "Path" to q("/w/old.kt"), "Content" to q("all"), "Overwrite" to "true"),
        )
        for (i in 2..5) result(i, "OK")
        assertEquals(listOf(1 to 2, 3 to 2, 2 to 0, 1 to 0), tools.map { it.diffs.single().let { d -> d.added to d.removed } })
        assertEquals(listOf(FileChange.Modified, FileChange.Modified, FileChange.Added, FileChange.Modified), tools.map { it.diffs.single().change })
        assertTrue(steps.all { it.kind == StepKind.Edit && it.diff != null })
        assertEquals("+1 −2", steps.first().note)
        val line = ChatTurns.line(tools.first(), ChatTurns.Steps(activity.turns()))
        assertEquals(listOf<Any?>("/w/a.kt", 1, 2), listOf(line.text, line.added, line.removed))
    }

    @Test
    fun argumentsCutShortKeepWhatTheyHave() {
        user(0, "Edit")
        plan(
            1,
            call("run_command", "CommandLine" to "\"echo \\\"hi\\\"\\ncat <<EOF\\u4e\n<truncated 512 bytes>"),
            call("edit_file", "Path" to q("/w/b.kt"), "Edits" to "[{\"Target\":\"x\",\"Replacement\":\"y\"},{\"Target\":\"long\\n\n<truncated 90 bytes>"),
            call("read_file", "Path" to "/w/plain.kt", "StartLine" to "5"),
            call("edit_file", "Path" to q("/w/c.kt"), "Edits" to "[{\"Tar\n<truncated 90 bytes>"),
        )
        assertEquals("echo \"hi\"\ncat <<EOF\n… (512 bytes more)", tools[0].input)
        assertEquals(1 to 1, tools[1].diffs.single().let { it.added to it.removed })
        assertEquals("/w/plain.kt", tools[2].summary)
        assertTrue(tools[3].diffs.isEmpty())
        assertEquals("/w/c.kt", tools[3].summary)
    }

    @Test
    fun plansQuestionsAndTasksReadAsWords() {
        user(0, "Plan")
        plan(
            1,
            call("update_steps", "steps" to """[{"status":"done","title":"Read"},{"status":"in_progress","title":"Write"},{"status":"pending","title":"Test"}]"""),
            call("ask_question", "questions" to """[{"question":"Which one?","options":["A","B"]}]"""),
            call("manage_task", "Action" to q("status"), "TaskId" to q("task-7")),
            call("search_web", "query" to q("kotlin flow")),
            call("grep_search", "Query" to q("TODO"), "SearchPath" to q("/w/src")),
        )
        assertEquals(listOf("Updated the plan", "Which one?", "status task-7", "kotlin flow", "TODO"), tools.map { it.summary })
        assertEquals("☑ Read\n▸ Write\n☐ Test", steps[0].detail)
        assertEquals(listOf(StepKind.Plan, StepKind.Tool, StepKind.Tool, StepKind.Web, StepKind.Read), steps.map { it.kind })
    }

    @Test
    fun recordsWithoutWordsOrPlaceAreSkipped() {
        t.feed("""{"type":"USER_INPUT","content":"no step"}""")
        t.feed("""{"step_index":3}""")
        t.feed("""{"step_index":4,"type":"SYSTEM_MESSAGE","content":"harness"}""")
        assertTrue(t.items().isEmpty())
        assertNull(t.use)
    }
}
