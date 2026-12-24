package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.activity.CodexActivity
import com.makefunstuff.herdr.core.activity.StepKind
import com.makefunstuff.herdr.core.activity.StepState
import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.CodexTranscript
import com.makefunstuff.herdr.core.chat.ToolState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What Codex runs shows while it runs, though its log tells of a command in full only once it ended. */
class CodexCallsTest {
    private val activity = CodexActivity()
    private val t = CodexTranscript().also { it.activity = activity }
    private var clock = 0
    private fun line(type: String, payload: String) = t.feed("""{"timestamp":"2026-12-20T10:%02d:00Z","type":"$type","payload":$payload}""".format(clock++))
    private fun item(json: String) = line("event_msg", """{"type":"item_completed","item":$json}""")
    private fun call(id: String, name: String, arguments: String) = line("response_item", """{"type":"function_call","name":"$name","call_id":"$id","arguments":"$arguments"}""")
    private fun output(id: String, text: String) = line("response_item", """{"type":"function_call_output","call_id":"$id","output":"$text"}""")
    private fun ran(id: String, command: String, output: String) =
        item("""{"type":"CommandExecution","id":"$id","command":["bash","-lc","$command"],"status":"completed","exit_code":0,"aggregated_output":"$output"}""")
    private fun begin() = item("""{"type":"UserMessage","id":"u1","content":[{"type":"text","text":"go"}]}""")

    private val tools get() = t.items().filterIsInstance<ChatItem.Tool>()
    private val steps get() = activity.turns().flatMap { it.steps }

    @Test
    fun aCommandShowsWhileItRunsAndItsItemTakesItsPlace() {
        begin()
        call("c1", "exec_command", """{\"cmd\":\"./gradlew test\"}""")
        assertEquals("./gradlew test" to ToolState.Running, tools.single().let { it.summary to it.state })
        assertEquals(StepKind.Test to StepState.Running, steps.single().let { it.kind to it.state })
        ran("c1", "./gradlew test", "BUILD SUCCESSFUL")
        // The raw output comes after the item and says less.
        output("c1", "Chunk ID: 1")
        assertEquals(ToolState.Done to "BUILD SUCCESSFUL", tools.single().let { it.state to it.output })
        assertEquals(StepState.Done to "BUILD SUCCESSFUL", steps.single().let { it.state to it.output })
    }

    @Test
    fun anEditOfTwoFilesTakesTheCallsPlace() {
        begin()
        call("e1", "apply_patch", """*** Begin Patch\n*** Update File: a.kt\n@@\n-x\n+y\n*** End Patch""")
        call("c2", "exec_command", """{\"cmd\":\"ls\"}""")
        item("""{"type":"FileChange","id":"e1","status":"completed","changes":{"a.kt":{"type":"add","content":"y"},"b.kt":{"type":"add","content":"z"}}}""")
        assertEquals(listOf("e1", "c2"), tools.map { it.id })
        assertEquals(listOf("e1/a.kt", "c2", "e1/b.kt"), steps.map { it.id })
        assertEquals(listOf(StepState.Done, StepState.Running, StepState.Done), steps.map { it.state })
        // The step moved to is still found by its call.
        ran("c2", "ls", "a.kt")
        assertTrue(steps.none { it.state == StepState.Running })
    }

    @Test
    fun aCallWithoutAnItemEndsWithItsOutputAndInputToACommandIsNoCall() {
        begin()
        call("p1", "update_plan", """{\"plan\":[{\"step\":\"Look\",\"status\":\"completed\"}]}""")
        call("w1", "write_stdin", """{\"session_id\":1,\"chars\":\"\"}""")
        output("w1", "more")
        output("p1", "Plan updated")
        assertEquals(listOf("Updated the plan" to ToolState.Done), tools.map { it.summary to it.state })
        assertEquals(listOf(StepKind.Plan to StepState.Done), steps.map { it.kind to it.state })
    }

    @Test
    fun itemsNumberedApartFromTheirCallsShowOnce() {
        begin()
        call("c1", "exec_command", """{\"cmd\":\"ls\"}""")
        ran("item_7", "ls", "a.kt")
        output("c1", "a.kt")
        call("c2", "exec_command", """{\"cmd\":\"pwd\"}""")
        ran("item_8", "pwd", "/w")
        assertEquals(listOf("item_7", "item_8"), tools.map { it.id })
        assertEquals(listOf("item_7", "item_8"), steps.map { it.id })
    }

    @Test
    fun aPageStartingInTheMiddleOfACallRecovers() {
        begin()
        call("c2", "exec_command", """{\"cmd\":\"ls\"}""")
        // Its call is on the page before.
        ran("c1", "pwd", "/w")
        ran("c2", "ls", "a.kt")
        call("c3", "exec_command", """{\"cmd\":\"date\"}""")
        assertEquals(listOf("c1", "c2", "c3"), tools.map { it.id })
        assertEquals(ToolState.Running, tools.last().state)
        line("event_msg", """{"type":"turn_aborted"}""")
        assertTrue(tools.none { it.state == ToolState.Running })
    }
}
