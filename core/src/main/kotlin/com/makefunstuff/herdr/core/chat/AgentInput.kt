package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.api.AgentStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * What the agent chat and a notification's buttons send to an agent: keys, and words, through its
 * [AgentPort] (classic herdr's or herdr-core's).
 */
object AgentInput {
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    /**
     * One answer at a time in a pane: the person's No is arrows and then Enter, and an Enter of
     * [AutoApprover]'s in between would pick another option. Who comes second reads the screen again.
     */
    internal suspend fun <T> alone(paneId: String, block: suspend () -> T): T = locks.getOrPut(paneId) { Mutex() }.withLock { block() }

    /** Presses [keys] in the agent's pane ([named]: an agent herdr started itself). */
    suspend fun keys(api: AgentPort, paneId: String, keys: List<String>, named: Boolean) = api.keys(paneId, keys, named)

    /**
     * Sends [text]: as a prompt to a [named] agent at rest, typed with Enter into a [blocked] one (it
     * answers the question) or into a pane with no agent herdr knows.
     */
    suspend fun send(api: AgentPort, paneId: String, text: String, named: Boolean, blocked: Boolean) {
        if (!named || blocked) return api.type(paneId, text)
        // It became blocked between the snapshot and the send: answer the question instead.
        if (!api.prompt(paneId, text)) api.type(paneId, text)
    }

    /** The question on the agent's screen now, read again; null when it shows none. */
    suspend fun promptNow(api: AgentPort, paneId: String): BlockedPrompt? =
        BlockedPrompt.parse(api.read(paneId, lines = 80, visible = true))

    /**
     * Picks option [index] of [asked], once the agent's screen still shows that question with those
     * choices: an answer pressed on a question that changed in the meantime would go to another one.
     * The keys count from where the cursor is now. Throws [Changed] when it moved on.
     */
    suspend fun choose(api: AgentPort, paneId: String, asked: BlockedPrompt, index: Int, named: Boolean) = alone(paneId) {
        val now = current(api, paneId, asked)
        pressChoice(api, paneId, now.keysFor(index), named)
    }

    /**
     * Sends a menu choice's keys one step at a time when navigation moves precede Enter: Ink/React
     * TUIs such as agy can drop or race arrow+Enter that arrive in the same PTY write.
     */
    private suspend fun pressChoice(api: AgentPort, paneId: String, sequence: List<String>, named: Boolean) {
        if (sequence.size <= 1) {
            keys(api, paneId, sequence, named)
            return
        }
        sequence.forEachIndexed { i, key ->
            if (i > 0) delay(if (key == "enter") ENTER_AFTER_MOVE_MS else MOVE_STEP_MS)
            keys(api, paneId, listOf(key), named)
        }
    }

    /** Picks option [index] of [now], just read off the screen by [AutoApprover], which compared it itself. */
    internal suspend fun press(api: AgentPort, paneId: String, now: BlockedPrompt, index: Int, named: Boolean) =
        pressChoice(api, paneId, now.keysFor(index), named)

    private const val MOVE_STEP_MS = 60L
    private const val ENTER_AFTER_MOVE_MS = 120L
    private const val READ_ATTEMPTS = 3
    private const val READ_RETRY_MS = 150L

    /** Ticks exactly [wanted] of a multiple choice and sends it, on the same question as [asked]. */
    suspend fun tick(api: AgentPort, paneId: String, asked: BlockedPrompt, wanted: Set<Int>, named: Boolean) = alone(paneId) {
        val now = current(api, paneId, asked)
        keys(api, paneId, now.keysForTicks(wanted), named)
    }

    /** Your own words as the answer: the cursor to "Type something.", the words, Enter. */
    suspend fun typeAnswer(api: AgentPort, paneId: String, asked: BlockedPrompt, text: String, named: Boolean) = alone(paneId) {
        val now = current(api, paneId, asked)
        val move = now.keysToType() ?: throw IOException("This question takes only its choices.")
        if (move.isNotEmpty()) keys(api, paneId, move, named)
        api.type(paneId, text)
    }

    /**
     * "No, and tell it what to do differently" with your words: picks that option on the same question,
     * waits for the agent to take its input again (up to [waitMs]), then sends [text] as the next prompt.
     */
    suspend fun refuseAndTell(api: AgentPort, paneId: String, asked: BlockedPrompt, index: Int, text: String, named: Boolean, waitMs: Long = 4_000) {
        choose(api, paneId, asked, index, named)
        var blocked = true
        val until = System.currentTimeMillis() + waitMs
        while (blocked && System.currentTimeMillis() < until) {
            delay(250)
            blocked = api.status(paneId) == AgentStatus.Blocked
        }
        send(api, paneId, text, named, blocked = blocked)
    }

    private suspend fun current(api: AgentPort, paneId: String, asked: BlockedPrompt): BlockedPrompt {
        var last: BlockedPrompt? = null
        repeat(READ_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(READ_RETRY_MS)
            val now = promptNow(api, paneId)
            last = now
            if (now != null && asked.same(now)) return now
        }
        val reason = asked.diffReason(last)
        val extra = if (reason == "details") asked.detailsDiffPreview(last) else null
        throw Changed(reason, extra)
    }

    /** The question on screen is not the one answered any more. */
    class Changed(reason: String? = null, detail: String? = null) : IOException(
        when {
            reason.isNullOrBlank() -> "The question changed. Look at it again and answer."
            detail.isNullOrBlank() -> "The question changed ($reason). Look at it again and answer."
            else -> "The question changed ($reason) [$detail]. Look at it again and answer."
        },
    )

    /**
     * Picks option [index] ([label]) of [question], the one the person was shown: only while the
     * agent still waits and its screen, read again now, asks that same question with that option
     * there. A notification's button and a card's Yes and No both answer through this.
     */
    suspend fun choose(
        api: AgentPort,
        paneId: String,
        question: String,
        index: Int,
        label: String,
        details: List<String>,
        named: Boolean = true,
    ) = alone(paneId) {
        if (named && api.status(paneId) != AgentStatus.Blocked) throw IOException("It isn't waiting any more.")
        var matched: BlockedPrompt? = null
        for (attempt in 0 until READ_ATTEMPTS) {
            if (attempt > 0) delay(READ_RETRY_MS)
            val prompt = promptNow(api, paneId)
            // The same question can ask about another command: what it shows of it ([details]) must match too.
            if (prompt != null &&
                BlockedPrompt.normText(prompt.question) == BlockedPrompt.normText(question) &&
                BlockedPrompt.sameDetails(prompt.details, details) &&
                prompt.options.getOrNull(index)?.label?.let(BlockedPrompt::compactText) == BlockedPrompt.compactText(label)
            ) {
                matched = prompt
                break
            }
        }
        val prompt = matched ?: throw IOException("The question changed. Open the chat to answer it.")
        pressChoice(api, paneId, prompt.keysFor(index), named = named)
    }
}
