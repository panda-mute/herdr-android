package com.makefunstuff.herdr.ui.agents

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.makefunstuff.herdr.core.api.AgentInfo
import com.makefunstuff.herdr.core.guard.Guarded
import com.makefunstuff.herdr.data.AutoGrant
import com.makefunstuff.herdr.ui.common.LocalContainer
import com.makefunstuff.herdr.ui.common.LocalGuard
import com.makefunstuff.herdr.ui.design.HerdrIcons
import com.makefunstuff.herdr.ui.design.Notice
import com.makefunstuff.herdr.ui.design.PrimaryButton
import com.makefunstuff.herdr.ui.design.QuietButton
import com.makefunstuff.herdr.ui.design.SecondaryButton
import com.makefunstuff.herdr.ui.design.SegmentedPills
import com.makefunstuff.herdr.ui.design.SwitchRow
import com.makefunstuff.herdr.ui.manage.ManageSheet
import com.makefunstuff.herdr.ui.theme.Herdr
import com.makefunstuff.herdr.ui.theme.Space

/** How long it may be on, in minutes: never without an end. */
private val TIMES = listOf(30 to "30 min", 60 to "1 h", 240 to "4 h")

/** Under the chat's status while the app answers for the person: how long still, how many, what it left, and Stop. */
@Composable
internal fun AutoApproveStrip(grant: AutoGrant, now: () -> Long, waiting: Boolean, onOpen: () -> Unit, onStop: () -> Unit) {
    val c = Herdr.colors
    val left = grant.leaves?.takeIf { waiting }
    Row(
        Modifier.fillMaxWidth().background(c.tint(c.notice)).clickable(onClickLabel = "Auto-approve", onClick = onOpen).padding(start = Space.screen),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HerdrIcons.ShieldCheck, null, tint = c.notice, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(Space.s))
        Text(
            if (left != null) "Left for you: $left"
            else listOfNotNull("Auto-approve", grant.left(now()), "${grant.approved} approved".takeIf { grant.approved > 0 }).joinToString(" · "),
            style = MaterialTheme.typography.labelLarge, color = c.strong, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        QuietButton(onClick = onStop) { Text("Stop") }
    }
}

/** Turns auto-approve on for one agent, for a while, after the fingerprint; or off, which asks nothing. */
@Composable
internal fun AutoApproveSheet(machineId: String, agent: AgentInfo, name: String, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val guard = LocalGuard.current
    val auto = container.autoApprove
    val grants by auto.grants.collectAsStateWithLifecycle()
    val grant = grants[AutoGrant.key(machineId, agent.paneId)]
    var time by rememberSaveable { mutableIntStateOf(1) }
    var everything by rememberSaveable { mutableStateOf(grant?.everything ?: false) }
    val c = Herdr.colors
    ManageSheet("Auto-approve", name, onDismiss) {
        Column(Modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            Text(
                "The app answers Yes to this agent's commands and file edits by itself, one at a time.",
                style = MaterialTheme.typography.bodyMedium, color = c.text,
            )
            Text(
                "Always yours: “always allow”, plans, trusting a folder, and questions with choices.",
                style = MaterialTheme.typography.bodyMedium, color = c.muted,
            )
            SegmentedPills(TIMES.map { it.second }, time, onSelect = { time = it })
            SwitchRow(
                "Risky ones too",
                detail = if (everything) "Approved like the others" else "Deleting, pushing, installing, keys and settings wait for you",
                checked = everything,
            ) { everything = it }
            if (everything) Notice(
                "It will also delete, push, deploy and run tools the app doesn't know. That can't be undone from here.",
                color = c.red, icon = HerdrIcons.TriangleAlert,
            )
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(if (grant == null) "Turn on for ${TIMES[time].second}" else "Set again for ${TIMES[time].second}") {
                    val minutes = TIMES[time].first
                    guard.run(Guarded.AutoApprove, "Auto-approve for ${TIMES[time].second}?", if (everything) "$name, risky ones too" else name) {
                        auto.start(machineId, agent, name, everything, minutes)
                        onDismiss()
                    }
                }
                if (grant != null) SecondaryButton("Turn off") { auto.stop(grant.key); onDismiss() }
            }
        }
    }
}
