package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.activity.AgyActivity
import kotlinx.serialization.json.JsonObject

/** Antigravity CLI's append-only step transcript ([AgyRecords]): `transcript_full.jsonl`, or where there is none `transcript.jsonl`, which cuts long texts. */
class AgyTranscript : Transcript() {
    private val records = AgyRecords()

    override fun read(obj: JsonObject) {
        obj.str("model")?.let { model(it) }
        // The timeline reads each record first, by the same rules: what it made of it serves both.
        for (e in (activity as? AgyActivity)?.eventsOf(obj) ?: records.read(obj, recordOffset)) when (e) {
            is AgyEvent.Said -> put(ChatItem.User(e.id, e.text))
            is AgyEvent.Thought -> thought(e.id, e.text)
            is AgyEvent.Answered -> put(ChatItem.Agent(e.id, e.text))
            is AgyEvent.Called -> put(ChatItem.Tool(e.id, e.call.name, e.call.summary, input = e.call.detail, diffs = e.call.diffs))
            is AgyEvent.Returned -> finishTool(e.id, e.output, e.failed)
            is AgyEvent.Abandoned -> settleTools()
            is AgyEvent.Noticed -> put(ChatItem.Notice(e.id, e.text))
            is AgyEvent.Rewound -> drop(e.ids)
            is AgyEvent.Used -> requestUsage(e.context, e.output, e.cached)
        }
    }

    companion object {
        internal fun userText(text: String): String = AgyRecords.userText(text)
    }
}
