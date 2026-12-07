package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.usage.*
import kotlin.test.*

class SessionUsageTest {
    private val codex = ProviderUsage("codex", "Codex", ProviderKind.Subscription, match = listOf("codex"))
    private val claude = ProviderUsage("claude", "Claude", ProviderKind.Subscription, match = listOf("claude"))
    private val report = UsageReport(1, providers = listOf(claude, codex))
    @Test fun accountCandidateIsScopedToCliAndNativeModel() {
        assertEquals(codex, SessionUsage.candidate("codex", "gpt-5.5", report))
        assertEquals(claude, SessionUsage.candidate("claude", "claude-opus-5-5", report))
    }
    @Test fun thirdPartyAndUnknownModelsDoNotInheritSubscription() {
        assertNull(SessionUsage.candidate("codex", "remote-magpie/pipio/gpt-6-astra", report))
        assertNull(SessionUsage.candidate("codex", null, report))
        assertNull(SessionUsage.candidate("agy", "claude-opus-5-5", report))
        assertNull(SessionUsage.candidate("codex", "custom-model", report))
    }
}
