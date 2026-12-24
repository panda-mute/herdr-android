package com.makefunstuff.herdr.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.makefunstuff.herdr.data.AutoApproved
import com.makefunstuff.herdr.ui.agents.clock
import com.makefunstuff.herdr.ui.common.LocalContainer
import com.makefunstuff.herdr.ui.common.LocalGuard
import com.makefunstuff.herdr.ui.design.HerdrIcons
import com.makefunstuff.herdr.ui.design.HerdrTopBar
import com.makefunstuff.herdr.ui.design.QuietButton
import com.makefunstuff.herdr.ui.design.QuietCard
import com.makefunstuff.herdr.ui.design.SwitchRow
import com.makefunstuff.herdr.ui.theme.Herdr
import com.makefunstuff.herdr.ui.theme.Space
import kotlinx.coroutines.delay

/** Settings' way to the advanced mode, with whether it is on. */
@Composable
fun AutoApproveRow(onOpen: () -> Unit) {
    val auto = LocalContainer.current.autoApprove
    val st by auto.state.collectAsStateWithLifecycle()
    val grants by auto.grants.collectAsStateWithLifecycle()
    val c = Herdr.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onOpen).padding(vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HerdrIcons.ShieldCheck, null, tint = c.muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text("Auto-approve", style = MaterialTheme.typography.titleMedium, color = c.strong)
            Text(
                when {
                    !st.on -> "Advanced · off"
                    grants.isEmpty() -> "Advanced · on for no agent now"
                    grants.size == 1 -> "Advanced · on for ${grants.values.first().name}"
                    else -> "Advanced · on for ${grants.size} agents"
                },
                style = MaterialTheme.typography.bodySmall, color = if (grants.isEmpty()) c.muted else c.notice,
            )
        }
        Spacer(Modifier.width(Space.s))
        Icon(HerdrIcons.ChevronRight, null, tint = c.muted, modifier = Modifier.size(18.dp))
    }
}

/** The advanced mode: its switch, the agents it is on for now, and what it approved. */
@Composable
fun AutoApproveScreen(nav: NavHostController) {
    val container = LocalContainer.current
    val guard = LocalGuard.current
    val auto = container.autoApprove
    val st by auto.state.collectAsStateWithLifecycle()
    val grants by auto.grants.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(container.clock()) }
    LaunchedEffect(grants.isEmpty()) {
        while (grants.isNotEmpty()) {
            now = container.clock()
            delay(10_000)
        }
    }
    val c = Herdr.colors
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = c.ground,
        topBar = { HerdrTopBar("Auto-approve", subtitle = "Settings", onBack = { nav.popBackStack() }) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize().padding(horizontal = Space.screen),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(top = Space.m, bottom = Space.xl),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            item {
                QuietCard(padded = true) {
                    SwitchRow("Allow auto-approve", detail = "Then turn it on for an agent in its chat's ⋯ menu, for up to 4 hours", checked = st.on) { on ->
                        if (on) guard.check("Allow auto-approve?") { auto.setOn(true) } else auto.setOn(false)
                    }
                }
            }
            item {
                Text(
                    "The app then answers Yes to that agent's commands and file edits by itself, also while it is closed: a notification stays up, with Stop.\n\n" +
                        "It leaves to you what deletes, pushes, installs or touches keys, unless you allow those too, and always “always allow”, plans, trusting a folder and questions with choices.\n\n" +
                        "It goes by the words of a command. It can't see what a script does inside, so it saves taps and doesn't protect the machine.",
                    style = MaterialTheme.typography.bodyMedium, color = c.muted,
                )
            }
            if (grants.isNotEmpty()) item {
                QuietCard(padded = true) {
                    Column {
                        Text("On now", style = MaterialTheme.typography.titleSmall, color = c.muted)
                        grants.values.sortedBy { it.until }.forEach { g ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(g.name, style = MaterialTheme.typography.titleMedium, color = c.strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(g.left(now), "${g.approved} approved", "risky ones too".takeIf { g.everything }).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall, color = if (g.everything) c.dangerText else c.muted,
                                    )
                                }
                                QuietButton(onClick = { auto.stop(g.key) }) { Text("Stop") }
                            }
                        }
                    }
                }
            }
            if (st.log.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Approved for you", style = MaterialTheme.typography.titleSmall, color = c.muted, modifier = Modifier.weight(1f))
                        QuietButton(onClick = { auto.clearLog() }) { Text("Clear") }
                    }
                }
                items(st.log) { Approved(it, clock(it.at, now, container.zone())) }
            }
        }
    }
}

@Composable
private fun Approved(a: AutoApproved, at: String) {
    val c = Herdr.colors
    Column(Modifier.fillMaxWidth()) {
        Text(a.what, style = MaterialTheme.typography.bodySmall.copy(fontFamily = com.makefunstuff.herdr.ui.theme.Mono), color = c.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Text("$at · ${a.agent}", style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
