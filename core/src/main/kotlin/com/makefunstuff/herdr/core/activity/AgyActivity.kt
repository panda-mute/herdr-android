package com.makefunstuff.herdr.core.activity

import com.makefunstuff.herdr.core.chat.AgyEvent
import com.makefunstuff.herdr.core.chat.AgyRecords
import com.makefunstuff.herdr.core.chat.str
import kotlinx.serialization.json.JsonObject

/** agy's transcript as timed turns, read by the same rules and with the same ids as the chat ([AgyRecords]). */
class AgyActivity(prefix: String = "") : ActivityLog(prefix) {
    private val records = AgyRecords()
    private var newest: Pair<JsonObject, List<AgyEvent>>? = null

    /** What record [o] said, when it is the one just read. */
    internal fun eventsOf(o: JsonObject): List<AgyEvent>? = newest?.takeIf { it.first === o }?.second

    override fun read(o: JsonObject) {
        val at = time(o.str("created_at"))
        o.str("model")?.let { model = "agy/$it" }
        val events = records.read(o, recordOffset)
        newest = o to events
        for (e in events) when (e) {
            is AgyEvent.Said -> turn(e.id, e.text, at)
            is AgyEvent.Answered -> step(Step(e.id, StepKind.Message, firstLine(e.text), at, at, detail = e.text))
            is AgyEvent.Called -> {
                val diff = e.call.diffs.firstOrNull()
                step(
                    Step(
                        e.id, e.call.kind, firstLine(e.call.summary), at, at, StepState.Running, detail = e.call.detail,
                        path = e.call.path?.takeIf { e.call.kind == StepKind.Read || e.call.kind == StepKind.Edit },
                        diff = diff, tool = e.call.name, note = diff?.let { "+${it.added} −${it.removed}" },
                    ),
                )
            }
            is AgyEvent.Returned -> finish(e.id, maxOf(at, e.ended), e.failed, e.exit, e.output) { s ->
                s.copy(
                    at = if (e.started > 0) maxOf(s.at, e.started) else s.at,
                    note = if (e.background) "in the background" else if (s.kind == StepKind.Test) Tools.testSummary(e.output) else s.note,
                )
            }
            is AgyEvent.Abandoned -> settle()
            is AgyEvent.Noticed -> notice(e.id, e.text, at, e.failed)
            is AgyEvent.Rewound -> drop(e.ids)
            is AgyEvent.Thought, is AgyEvent.Used -> Unit
        }
        touch(at)
    }
}
