package com.makefunstuff.herdr.data

import com.makefunstuff.herdr.core.api.AgentInfo
import com.makefunstuff.herdr.core.api.AgentStatus
import com.makefunstuff.herdr.core.chat.AgentPort
import com.makefunstuff.herdr.core.chat.AgySettings
import com.makefunstuff.herdr.core.chat.AutoApprover
import com.makefunstuff.herdr.core.host.HostSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Auto-approve for one agent, until [until]. */
data class AutoGrant(
    val machineId: String,
    val paneId: String,
    /** What its chat is called. */
    val name: String,
    /** The agent it is for: another one in the same pane later is not. */
    val terminalId: String,
    val kind: String?,
    /** Also what can't be taken back, and what isn't recognised. */
    val everything: Boolean,
    val until: Long,
    val approved: Int = 0,
    /** Why the question it asks now is left to the person; null when it asks none, or it is being answered. */
    val leaves: String? = null,
    val id: Long = 0,
) {
    val key: String get() = key(machineId, paneId)

    /** "42 min left". */
    fun left(now: Long): String {
        val min = ((until - now + 59_999) / 60_000).coerceAtLeast(0)
        return if (min >= 120 || min == 60L) "${(min + 30) / 60} h left" else "$min min left"
    }

    companion object {
        fun key(machineId: String, paneId: String) = "$machineId/$paneId"
    }
}

/** One Yes the app gave by itself. */
@Serializable
data class AutoApproved(val at: Long, val agent: String, val what: String)

@Serializable
data class AutoApproveState(
    /** The advanced mode: only then can it be turned on for an agent. */
    val on: Boolean = false,
    /** What was approved, newest first. */
    val log: List<AutoApproved> = emptyList(),
)

/**
 * Answers Yes to an agent's plain questions by itself (what it answers: `AutoApproval`), for the agents the
 * person turned it on for, each for a while. The mode and the list of what was approved are kept; the agents
 * are not: with the app's process gone, it is off.
 */
class AutoApprove(
    private val scope: CoroutineScope,
    private val file: File,
    /** Runs a block with a machine connected, also while the app is closed. */
    private val connect: suspend (machineId: String, block: suspend (Link) -> Unit) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onApproved: (machineId: String, paneId: String) -> Unit = { _, _ -> },
) {
    /** A connected machine, as this needs it. */
    interface Link {
        /** Still the same machine, in the app and turned on. */
        val valid: Boolean
        /** Its agents; null while they aren't known (not connected, or not all read). */
        val agents: List<AgentInfo>?
        suspend fun port(paneId: String): AgentPort
        /** Returns once something changed there, or after [ms]. */
        suspend fun changed(ms: Long)
        fun refresh()
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AutoApproveState> = _state.asStateFlow()

    private val _grants = MutableStateFlow<Map<String, AutoGrant>>(emptyMap())
    /** The agents it is on for now, by [AutoGrant.key]. */
    val grants: StateFlow<Map<String, AutoGrant>> = _grants.asStateFlow()

    private val jobs = HashMap<String, Job>()
    private val ids = AtomicLong()

    /** Turns the mode on or off; off, it ends for every agent at once. */
    fun setOn(on: Boolean) {
        change { it.copy(on = on) }
        if (!on) stopAll()
    }

    fun clearLog() = change { it.copy(log = emptyList()) }

    /** Turns it on for [agent] for [minutes], in place of what was set for it before. */
    @Synchronized
    fun start(machineId: String, agent: AgentInfo, name: String, everything: Boolean, minutes: Int) {
        if (!_state.value.on) return
        val g = AutoGrant(
            machineId, agent.paneId, name, agent.terminalId, agent.agent, everything,
            until = clock() + minutes * 60_000L, id = ids.incrementAndGet(),
        )
        jobs.remove(g.key)?.cancel()
        _grants.update { it + (g.key to g) }
        // Not started before it is in [jobs], so ending can't come first.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                connect(machineId) { link -> follow(link, g) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // The machine is gone from the app: over.
            } finally {
                ended(g)
            }
        }
        jobs[g.key] = job
        job.start()
    }

    @Synchronized
    fun stop(key: String) {
        _grants.update { it - key }
        jobs.remove(key)?.cancel()
    }

    fun stopAll() = _grants.value.keys.forEach(::stop)

    @Synchronized
    private fun ended(g: AutoGrant) {
        if (_grants.value[g.key]?.id != g.id) return
        _grants.update { it - g.key }
        jobs.remove(g.key)
    }

    private fun live(g: AutoGrant) = _state.value.on && _grants.value[g.key]?.id == g.id && clock() < g.until

    private fun set(g: AutoGrant, f: (AutoGrant) -> AutoGrant) =
        _grants.update { all -> all[g.key]?.takeIf { it.id == g.id }?.let { all + (g.key to f(it)) } ?: all }

    private suspend fun follow(link: Link, g: AutoGrant) {
        val agy = AgySettings.supports(g.kind)
        val approver = AutoApprover(g.paneId, agy, everything = { g.everything }, allowed = { live(g) && link.valid })
        while (live(g) && link.valid) {
            val agents = link.agents
            val agent = agents?.firstOrNull { it.paneId == g.paneId }
            // Gone, or another agent in its place: this was not for that one.
            if (agents != null && (agent == null || agent.terminalId != g.terminalId || agent.agent != g.kind)) return
            val left = (g.until - clock()).coerceAtLeast(1)
            if (agent == null || (!agy && agent.agentStatus != AgentStatus.Blocked)) {
                set(g) { it.copy(leaves = null) }
                link.changed(minOf(IDLE_MS, left))
                continue
            }
            val step = try {
                approver.step(link.port(g.paneId))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The connection dropped: once it is back, the screen is read afresh.
                delay(RETRY_MS)
                continue
            }
            when (step) {
                is AutoApprover.Step.Approved -> {
                    set(g) { it.copy(approved = it.approved + 1, leaves = null) }
                    change { it.copy(log = (listOf(AutoApproved(clock(), g.name, step.what)) + it.log).take(LOG)) }
                    onApproved(g.machineId, g.paneId)
                    link.refresh()
                }
                is AutoApprover.Step.Left -> { set(g) { it.copy(leaves = step.why) }; delay(minOf(LEFT_MS, left)) }
                AutoApprover.Step.Nothing -> { set(g) { it.copy(leaves = null) }; delay(minOf(if (agy) AGY_MS else NOTHING_MS, left)) }
            }
        }
    }

    @Synchronized
    private fun change(f: (AutoApproveState) -> AutoApproveState) {
        val next = f(_state.value)
        if (next == _state.value) return
        _state.value = next
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(AutoApproveState.serializer(), next))
            tmp.renameTo(file)
        }
    }

    private fun load(): AutoApproveState =
        runCatching { if (file.exists()) json.decodeFromString(AutoApproveState.serializer(), file.readText()) else null }.getOrNull() ?: AutoApproveState()

    companion object {
        private const val LOG = 200
        private const val IDLE_MS = 15_000L
        private const val RETRY_MS = 3_000L
        private const val LEFT_MS = 3_000L
        private const val NOTHING_MS = 700L
        /** agy doesn't say that it asks: its screen is read this often. */
        private const val AGY_MS = 2_500L

        /** The app's own machines. */
        fun links(hosts: HostManager): suspend (String, suspend (Link) -> Unit) -> Unit = { machineId, block ->
            hosts.borrow(machineId) { s -> block(SessionLink(hosts, s)) }
        }
    }

    private class SessionLink(private val hosts: HostManager, private val s: HostSession) : Link {
        override val valid get() = hosts.session(s.machine.id) === s && s.machine.enabled
        /** The state [agents] was last read from: a change since then isn't missed. */
        private var seen = s.state.value
        override val agents: List<AgentInfo>?
            get() {
                seen = s.state.value
                return seen.takeIf { it.online && it.agentsKnown }?.view?.agents
            }
        override suspend fun port(paneId: String) = s.awaitAgent(paneId)
        override suspend fun changed(ms: Long) {
            withTimeoutOrNull(ms) { s.state.first { it !== seen } }
        }
        override fun refresh() = s.refresh()
    }
}
