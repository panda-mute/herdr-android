package com.makefunstuff.herdr.ui.agents

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.makefunstuff.herdr.core.chat.*
import com.makefunstuff.herdr.core.usage.*
import com.makefunstuff.herdr.ui.design.*
import com.makefunstuff.herdr.ui.theme.Herdr
import com.makefunstuff.herdr.ui.theme.Space
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The same scope and percentage semantics for every CLI; acquisition stays provider-specific. */
@Composable
fun SessionUsageSheet(
    agent: String, use: ModelUse?, provider: ProviderUsage?, agyText: String?,
    busy: Boolean, problem: String?, readAt: Long?, now: Long, zone: ZoneId,
    onRefresh: () -> Unit, onAll: (() -> Unit)?, onDismiss: () -> Unit,
) {
    val c = Herdr.colors
    val agy = AgySettings.supports(agent)
    val quotas = remember(agyText) { AgyUsage.parse(agyText.orEmpty()) }
    HerdrSheet(onDismissRequest = onDismiss) {
        SheetTitle("Usage and limits", subtitle = agent)
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("Current session", style = MaterialTheme.typography.titleMedium, color = c.strong)
            Text(use?.model ?: "Model not reported yet", color = c.text)
            use?.effort?.let { Text("Reasoning: $it", color = c.muted) }
            Text("Context and last request", style = MaterialTheme.typography.titleMedium, color = c.strong)
            if (use == null || use.used <= 0) Text("Token usage not reported yet", color = c.muted)
            else {
                Text("Reported request tokens: ${ModelUse.tokens(use.used)}", color = c.text)
                use.percent?.let { Text("Context $it% occupied" + if (use.windowAssumed) " (estimated window)" else "", color = c.muted) }
                use.window?.let { Text("Context window: ${ModelUse.tokens(it)}", color = c.muted) }
                use.outputTokens?.let { Text("Output: ${ModelUse.tokens(it)} tokens", color = c.text) }
                use.cacheReadTokens?.let { Text("Cached input: ${ModelUse.tokens(it)} tokens", color = c.text) }
                Text("These are request counts, not the session's cumulative spend or account quota.", style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
            Text("Account quota and spending", style = MaterialTheme.typography.titleMedium, color = c.strong)
            problem?.let { Text(it, color = c.notice) }
            if (busy) Text("Refreshing…", color = c.muted)
            readAt?.takeIf { it > 0 }?.let {
                Text("Updated " + DateTimeFormatter.ofPattern("MMM d, HH:mm").withZone(zone).format(Instant.ofEpochSecond(it)) +
                    if (now - it > 300) " · older reading" else "", style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
            if (agy) {
                Text("From this signed-in agy session; quota is shared within each model group.", style = MaterialTheme.typography.bodySmall, color = c.muted)
                quotas.forEach { q -> QuotaCard(q.group, q.name, q.remaining, q.reset) }
                if (quotas.isEmpty()) Text(agyText ?: "Refresh when agy is idle to read its account quota.", color = c.muted)
            } else if (provider == null) {
                Text("Current provider account isn't identified. No subscription quota has been assigned to this session. View machine usage for other signed-in accounts.", color = c.muted)
            } else {
                Text(provider.name, style = MaterialTheme.typography.titleMedium, color = c.strong)
                Text("Account found on this machine. The session's billing account is not verified.", style = MaterialTheme.typography.bodySmall, color = c.muted)
                if (provider.error.isNotBlank()) Text(provider.error, color = c.notice)
                if (provider.stale || provider.note.isNotBlank()) Text(provider.note.ifBlank { "Cached account reading" }, color = c.notice)
                provider.limits.forEach { l ->
                    val reset = l.resets?.let { "Resets " + DateTimeFormatter.ofPattern("MMM d, HH:mm").withZone(zone).format(Instant.ofEpochSecond(it)) }
                    QuotaCard(provider.name, l.name, (100 - l.percent).coerceIn(0.0, 100.0),
                        if (l.resets?.let { it <= now } == true) "Reset time passed; refresh to confirm quota" else reset)
                }
                provider.spend?.let { s ->
                    s.balance?.let { Text("Account balance: ${UsageWords.money(it, s.currency)}", color = c.text) }
                    s.today?.let { Text("Account spend today: ${UsageWords.money(it, s.currency)}", color = c.text) }
                    s.month?.let { Text("Account spend this month: ${UsageWords.money(it, s.currency)}", color = c.text) }
                }
                if (provider.limits.isEmpty() && provider.spend == null) Text("No account quota or spending reported", color = c.muted)
            }
            TextButton(onClick = onRefresh, enabled = !busy) { Text("Refresh") }
            onAll?.let { TextButton(onClick = it) { Text("View machine usage · all providers") } }
        }
        Spacer(Modifier.height(Space.m))
    }
}

@Composable
private fun QuotaCard(group: String, name: String, remaining: Double, reset: String?) {
    val c = Herdr.colors
    Surface(Modifier.fillMaxWidth(), color = c.panel) {
        Column(Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(group, style = MaterialTheme.typography.labelMedium, color = c.muted)
            Text(name, color = c.strong)
            Text("${"%.1f".format(java.util.Locale.ROOT, remaining)}% remaining", style = MaterialTheme.typography.titleLarge, color = c.strong)
            LinearProgressIndicator(progress = { (remaining / 100).toFloat() }, modifier = Modifier.fillMaxWidth(), color = if (remaining < 20) c.notice else c.accent)
            reset?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted) }
        }
    }
}
