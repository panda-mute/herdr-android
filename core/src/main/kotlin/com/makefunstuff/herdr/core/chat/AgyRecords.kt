package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.activity.Diffs
import com.makefunstuff.herdr.core.activity.StepKind
import com.makefunstuff.herdr.core.activity.Tools
import com.makefunstuff.herdr.core.activity.todo
import com.makefunstuff.herdr.core.code.FileDiff
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.OffsetDateTime

/** What one record of agy's transcript says happened, for the chat and the timeline alike. */
internal sealed interface AgyEvent {
    data class Said(val id: String, val text: String) : AgyEvent
    data class Thought(val id: String, val text: String) : AgyEvent
    data class Answered(val id: String, val text: String) : AgyEvent
    data class Called(val id: String, val call: AgyCall) : AgyEvent

    /** Call [id] came back. [background]: it runs on as a task of agy's, which the transcript says no more about. */
    data class Returned(
        val id: String, val output: String?, val failed: Boolean, val exit: Int?, val background: Boolean,
        val started: Long, val ended: Long,
    ) : AgyEvent

    /** Calls [ids] will have no result: the turn moved on without them. */
    data class Abandoned(val ids: List<String>) : AgyEvent
    data class Noticed(val id: String, val text: String, val failed: Boolean) : AgyEvent

    /** You went back to an earlier message: everything with [ids] is no longer in the conversation. */
    data class Rewound(val ids: Set<String>) : AgyEvent
    data class Used(val context: Long, val output: Long?, val cached: Long?) : AgyEvent
}

/** A tool call of agy's, its arguments decoded. */
internal class AgyCall(val name: String, private val args: JsonObject) {
    val command: String? get() = args.str("CommandLine")
    val path: String? = PATHS.firstNotNullOfOrNull { args.str(it)?.trim()?.ifEmpty { null } }
    val kind: StepKind = when (name) {
        "run_command", "command_status" -> Tools.kind("shell", command)
        "view_file", "view_file_outline", "grep_search", "find_by_name", "list_dir" -> StepKind.Read
        "write_to_file", "replace_file_content", "multi_replace_file_content" -> StepKind.Edit
        "read_url_content" -> StepKind.Web
        else -> Tools.kind(name)
    }

    /** The one line worth showing: what agy says the call is for, the command, the file, the query. */
    val summary: String = args.str("toolSummary")?.trim()?.ifEmpty { null }
        ?: command?.trim()?.ifEmpty { null }
        ?: when (name) {
            "update_steps" -> "Updated the plan"
            "manage_task" -> listOfNotNull(args.str("Action"), args.str("TaskId")).joinToString(" ").ifEmpty { null }
            "ask_question" -> (args.arr("questions")?.firstOrNull() as? JsonObject)?.str("question")
            // What it looks for says more than the folder it looks in.
            "grep_search", "find_by_name" -> args.str("Query") ?: args.str("Pattern") ?: path
            else -> path ?: args.str("Query") ?: args.str("query")
        }
        ?: ToolSummary.of(name, args).ifEmpty { name }

    /** The files it changes; empty for anything but an edit, or one cut too short to tell. */
    val diffs: List<FileDiff> = if (kind == StepKind.Edit) edit() else emptyList()

    /** More than the summary: the command, the plan's steps, the arguments that matter. */
    val detail: String? = when {
        command != null -> command?.let(Transcript::clip)
        name == "update_steps" -> args.arr("steps").orEmpty().filterIsInstance<JsonObject>()
            .joinToString("\n") { todo(if (it.str("status") == "done") "completed" else it.str("status"), it.str("title")) }.ifEmpty { null }
        else -> ToolSummary.detail(JsonObject(args.filterKeys { it !in HARNESS }))
    }

    private fun edit(): List<FileDiff> {
        val file = path ?: return emptyList()
        fun pair(e: JsonObject): Pair<String, String>? {
            val old = OLD.firstNotNullOfOrNull { e.str(it) }
            val new = NEW.firstNotNullOfOrNull { e.str(it) }
            return if (old == null && new == null) null else old.orEmpty() to new.orEmpty()
        }
        val pairs = (args.arr("Edits") ?: args.arr("ReplacementChunks"))?.filterIsInstance<JsonObject>()?.mapNotNull(::pair).orEmpty()
            .ifEmpty { listOfNotNull(pair(args)) }
        if (pairs.isNotEmpty()) return listOfNotNull(Diffs.replaced(file, pairs))
        val content = args.str("Content") ?: args.str("CodeContent") ?: return emptyList()
        // Neither over a file that is there nor at the end of one: it is new.
        val fresh = args["Overwrite"].isFalse() && !args.bool("Append")
        return listOfNotNull(if (fresh) Diffs.added(file, content) else Diffs.replaced(file, "", content))
    }

    private fun JsonElement?.isFalse() = (this as? JsonPrimitive)?.contentOrNull == "false"

    companion object {
        private val PATHS = listOf("Path", "TargetFile", "AbsolutePath", "SearchPath", "DirectoryPath")
        private val OLD = listOf("Target", "TargetContent")
        private val NEW = listOf("Replacement", "ReplacementContent")
        /** Arguments for agy's own bookkeeping. */
        private val HARNESS = setOf("toolSummary", "toolAction", "WaitMsBeforeAsync", "NotificationTimeoutSeconds", "ArtifactMetadata", "ImageOptions")

        /**
         * In `transcript.jsonl` agy writes each argument as JSON in a string (`"Path": "\"/tmp/a\""`), a long
         * one cut short; in `transcript_full.jsonl` they are plain, and a file's text that is JSON stays text.
         */
        fun decode(args: JsonObject): JsonObject = if (!args.values.all(::encoded)) args else JsonObject(args.mapValues { (_, v) ->
            val raw = v.str() ?: return@mapValues v
            when (raw.firstOrNull()) {
                '"', '{', '[' -> parsed(raw) ?: cut(raw) ?: v
                else -> if (raw == "true" || raw == "false" || raw.toLongOrNull() != null) parsed(raw) ?: v else v
            }
        })

        private val SCALAR = Regex("""true|false|null|-?\d+(\.\d+)?""")

        private fun encoded(v: JsonElement): Boolean {
            val raw = v.str() ?: return false
            return when (raw.firstOrNull()) {
                '"', '{', '[' -> cutAt(raw) != null || parsed(raw) != null
                else -> SCALAR.matches(raw)
            }
        }

        private fun parsed(raw: String) = runCatching { TranscriptJson.parseToJsonElement(raw) }.getOrNull()

        private const val CUT = "<truncated "

        /** Where `…text\n<truncated 512 bytes>` has its mark, at the very end. */
        private fun cutAt(raw: String): Int? = raw.lastIndexOf(CUT).takeIf { it > 0 && raw.length - it < 40 }

        /** What is left of an argument cut short: a string's beginning, or the edits it still has whole. */
        private fun cut(raw: String): JsonElement? {
            val mark = cutAt(raw)
            val body = if (mark == null) raw else raw.substring(0, mark).trimEnd()
            if (raw.startsWith('"')) {
                val more = mark?.let { "\n… (${raw.substring(it + CUT.length).trimEnd('>', '\n', ' ')} more)" }
                return JsonPrimitive(unescaped(body.substring(1)) + more.orEmpty())
            }
            val edits = ArrayList<JsonObject>()
            var old: String? = null
            var at = 0
            while (true) {
                val key = body.indexOf('"', at).takeIf { it >= 0 } ?: break
                val keyEnd = stringEnd(body, key + 1)
                val name = body.substring(key + 1, keyEnd)
                at = keyEnd + 1
                if (name != "Target" && name != "Replacement") continue
                val start = body.indexOf('"', at).takeIf { it >= 0 } ?: break
                val end = stringEnd(body, start + 1)
                val text = unescaped(body.substring(start + 1, end))
                if (name == "Target") old = text
                else { edits += JsonObject(mapOf("Target" to JsonPrimitive(old.orEmpty()), "Replacement" to JsonPrimitive(text))); old = null }
                at = end + 1
            }
            return if (edits.isEmpty()) null else JsonArray(edits)
        }

        /** Where the JSON string whose inside starts at [from] ends: its closing quote, or the text's end. */
        private fun stringEnd(s: String, from: Int): Int {
            var i = from
            while (i < s.length && s[i] != '"') i += if (s[i] == '\\') 2 else 1
            return minOf(i, s.length)
        }

        /** The text of a JSON string's inside, whose end may be cut in the middle of an escape. */
        private fun unescaped(s: String): String {
            // The last escape, whole or not: none starts further from the end than `\u004e` is long.
            var i = 0
            var whole = s.length
            while (true) {
                i = s.indexOf('\\', i).takeIf { it >= 0 } ?: break
                val length = if (s.getOrNull(i + 1) == 'u') 6 else 2
                if (i + length > s.length) { whole = i; break }
                i += length
            }
            return parsed("\"" + s.substring(0, whole).replace("\n", "\\n") + "\"").str() ?: s
        }
    }
}

/**
 * Reads Antigravity CLI's public, append-only step transcript, a record at a time. The records carry
 * no call ids, but their order says which result is whose: the calls of the planner's step N answer
 * in the steps N+1, N+2, … as `GENERIC` records, one each, in the order they were made.
 */
internal class AgyRecords {
    /** The calls still waiting, by the step their result comes in. */
    private val expected = LinkedHashMap<Int, String>()

    /** What each step put in the conversation, oldest first, to take it out again when you go back. */
    private val shown = ArrayList<Pair<Int, String>>()
    private var last = -1
    /** A page can start among a call's results, its planner step on the page before. */
    private var begun = false
    private var rewinds = 0
    /** The planner step whose reply Gemini's filters held back; agy tells the model so in the next step. */
    private var blocked = -1

    fun read(o: JsonObject, offset: Long?): List<AgyEvent> {
        val index = (o["step_index"] as? JsonPrimitive)?.intOrNull ?: return emptyList()
        val type = o.str("type") ?: return emptyList()
        val out = ArrayList<AgyEvent>()
        if (index <= last && (type == "USER_INPUT" || type == "PLANNER_RESPONSE")) rewind(index, out)
        last = index
        // The place in the file, so a step taken again after going back is another item, and stays the same one whatever page is read first.
        val key = "agy-$index" + (offset?.let { "@$it" } ?: if (rewinds > 0) "r$rewinds" else "")
        val content = o.str("content").orEmpty()
        val status = o.str("status")
        fun show(id: String, event: AgyEvent) { shown += index to id; out += event }

        when (type) {
            "USER_INPUT" -> {
                begun = true
                abandon(out)
                val text = userText(content)
                if (text.isNotBlank() && o.str("source") == "USER_EXPLICIT") show(key, AgyEvent.Said(key, text))
            }
            "PLANNER_RESPONSE" -> {
                begun = true
                abandon(out)
                fun tokens(name: String) = (o[name] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
                val cached = tokens("cache_read_tokens")
                // `input_tokens` leaves out what came from the cache: both are in the context.
                tokens("input_tokens")?.let { out += AgyEvent.Used(it + (cached ?: 0), tokens("output_tokens"), cached) }
                o.str("thinking")?.takeIf { it.isNotBlank() }?.let { show("$key-thinking", AgyEvent.Thought("$key-thinking", it)) }
                if (content.isNotBlank()) show(key, AgyEvent.Answered(key, content))
                val stopped = status in CANCELLED || status in FAILED
                // DONE is the planner's own step: its calls have yet to run. Stopped, they never will.
                if (!stopped) o.arr("tool_calls").orEmpty().forEachIndexed { i, element ->
                    val call = element as? JsonObject ?: return@forEachIndexed
                    val name = call.str("name") ?: return@forEachIndexed
                    val id = "$key-call$i"
                    expected[index + 1 + i] = id
                    show(id, AgyEvent.Called(id, AgyCall(name, AgyCall.decode(call.obj("args") ?: JsonObject(emptyMap())))))
                }
                if (status in CANCELLED) show("$key-stop", AgyEvent.Noticed("$key-stop", "Interrupted", failed = false))
                else if (stopped && BLOCKED in o.str("error").orEmpty()) {
                    blocked = index
                    show("$key-stop", AgyEvent.Noticed("$key-stop", HELD_BACK, failed = true))
                } else if (stopped) show("$key-stop", AgyEvent.Noticed("$key-stop", problem(o.str("error")), failed = true))
            }
            "GENERIC" -> {
                val id = expected.remove(index)
                if (id != null) out += result(id, o, content, status)
                else if (begun && content.isNotBlank()) output(content).takeIf { it.isNotBlank() }?.let { show(key, AgyEvent.Noticed(key, Transcript.clip(it), failed = false)) }
            }
            "ERROR_MESSAGE" -> {
                val error = o.str("error") ?: content
                when {
                    BLOCKED !in error -> show(key, AgyEvent.Noticed(key, problem(error), failed = true))
                    // Said already, with the reply it is about.
                    blocked != index - 1 -> show(key, AgyEvent.Noticed(key, HELD_BACK, failed = true))
                }
            }
            "CHECKPOINT" -> show(key, AgyEvent.Noticed(key, "Conversation compacted", failed = false))
            // SYSTEM_MESSAGE includes harness instructions, not words from the human or model.
        }
        return out
    }

    private fun result(id: String, o: JsonObject, content: String, status: String?): AgyEvent.Returned {
        val text = output(content).ifBlank { o.str("error").orEmpty() }
        val exit = (o["exit_code"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull
            ?: EXITED.find(text.take(400))?.groupValues?.get(1)?.toIntOrNull()
        return AgyEvent.Returned(
            id, text.ifBlank { null },
            failed = status in FAILED || status in CANCELLED || (exit != null && exit != 0),
            exit = exit, background = status == "RUNNING",
            started = stamp(content, "Created At:"), ended = stamp(content, "Completed At:"),
        )
    }

    private fun abandon(out: MutableList<AgyEvent>) {
        if (expected.isEmpty()) return
        out += AgyEvent.Abandoned(expected.values.toList())
        expected.clear()
    }

    private fun rewind(to: Int, out: MutableList<AgyEvent>) {
        val gone = LinkedHashSet<String>()
        while (shown.isNotEmpty() && shown[shown.lastIndex].first >= to) gone += shown.removeAt(shown.lastIndex).second
        expected.clear()
        rewinds++
        if (gone.isNotEmpty()) out += AgyEvent.Rewound(gone)
    }

    companion object {
        private val CANCELLED = setOf("CANCELED", "CANCELLED")
        private val FAILED = setOf("ERROR", "FAILED")
        private const val BLOCKED = "blocked by content safety filters"
        private const val HELD_BACK = "Gemini's safety filters blocked this reply, so it can't be shown"
        private val EXITED = Regex("""Command exited with code (-?\d+)\.""")
        private val STAMPS = Regex("""^(?:(?:Created|Completed) At:[^\n]*\n?)+""")

        /** A result without the times agy puts in front, and with plain line ends. */
        fun output(content: String): String = content.replace("\r", "").replace(STAMPS, "").trim('\n')

        private fun stamp(content: String, label: String): Long = content.lineSequence().take(2).firstOrNull { it.startsWith(label) }
            ?.let { runCatching { OffsetDateTime.parse(it.removePrefix(label).trim()).toInstant().toEpochMilli() }.getOrNull() } ?: 0

        private fun problem(text: String?): String = text?.trim()?.ifEmpty { null }?.lineSequence()?.first()?.let { if (it.length > 300) it.take(300) + "…" else it } ?: "The agent hit an error"

        fun userText(text: String): String = Regex("<USER_REQUEST>\\s*([\\s\\S]*?)\\s*</USER_REQUEST>")
            .find(text)?.groupValues?.get(1)?.trim()
            ?: text.substringBefore("<ADDITIONAL_METADATA>").substringBefore("<USER_SETTINGS_CHANGE>").trim()
    }
}
