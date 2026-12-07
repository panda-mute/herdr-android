package com.makefunstuff.herdr.core.usage

/** A machine account is a candidate, never proof that a session bills that account. */
object SessionUsage {
    fun candidate(agent: String?, model: String?, report: UsageReport?): ProviderUsage? {
        if (agent !in setOf("claude", "codex") || model == null) return null
        // Provider-prefixed/custom models must not inherit the CLI's subscription account.
        if ('/' in model) return null
        val native = when (agent) {
            "claude" -> model.startsWith("claude-")
            "codex" -> model.startsWith("gpt-") || Regex("o[1-9][0-9]*(?:-.*)?").matches(model)
            else -> false
        }
        return if (native) UsageRules.providerFor(agent!!, report) else null
    }
}
