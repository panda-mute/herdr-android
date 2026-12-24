package com.makefunstuff.herdr.ui.agents

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.makefunstuff.herdr.core.chat.AgentRewind
import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.SentMatch
import com.makefunstuff.herdr.ui.design.DangerButton
import com.makefunstuff.herdr.ui.design.HerdrDialog
import com.makefunstuff.herdr.ui.design.LoadingState
import com.makefunstuff.herdr.ui.design.QuietButton
import com.makefunstuff.herdr.ui.design.SwitchRow
import com.makefunstuff.herdr.ui.manage.ManageSheet
import com.makefunstuff.herdr.ui.theme.Herdr
import com.makefunstuff.herdr.ui.theme.Space

/** Your words in [item], without the marks its pictures left. */
internal fun rewindWords(item: ChatItem.User): String = if (item.images > 0) SentMatch.withoutMarks(item.text) else item.text

/**
 * Which of your messages to go back to before ([AgentRewind.points], shown newest first), then what
 * that does, asked once more. [time]: when a message was sent, if known.
 */
@Composable
fun RewindSheet(
    agent: String,
    points: List<ChatItem.User>,
    time: (ChatItem.User) -> String?,
    onDismiss: () -> Unit,
    onRewind: (index: Int, code: Boolean) -> Unit,
) {
    var picked by remember { mutableStateOf<Int?>(null) }
    val c = Herdr.colors
    ManageSheet("Rewind", if (points.isEmpty()) "Nothing to go back to yet" else "Go back to before one of your messages", onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
            items(points.indices.reversed().toList(), key = { points[it].id }) { i ->
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Go back to before this") { picked = i }
                        .heightIn(min = 56.dp).padding(horizontal = Space.m, vertical = Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        rewindWords(points[i]).ifBlank { "A picture" }, Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    time(points[i])?.let {
                        Spacer(Modifier.width(Space.m))
                        Text(it, style = MaterialTheme.typography.labelMedium, color = c.muted, maxLines = 1)
                    }
                }
            }
        }
    }
    picked?.let { i ->
        RewindDialog(agent, rewindWords(points[i]), after = points.lastIndex - i, onDismiss = { picked = null }) { code -> onRewind(i, code) }
    }
}

@Composable
private fun RewindDialog(agent: String, words: String, after: Int, onDismiss: () -> Unit, onRewind: (code: Boolean) -> Unit) {
    var code by remember { mutableStateOf(false) }
    val c = Herdr.colors
    HerdrDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go back to before this?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(words, style = MaterialTheme.typography.bodyMedium, color = c.strong, maxLines = 4, overflow = TextOverflow.Ellipsis)
                val rest = when (after) { 0 -> ""; 1 -> ", with the one you sent after it"; else -> ", with the $after you sent after it" }
                Text("It leaves the conversation$rest and every answer since. It comes back to the message box, to change and send again.", color = c.muted)
                if (AgentRewind.restoresCode(agent)) SwitchRow(
                    "Put the files back too",
                    detail = "The files Claude edited since go back whole, also losing anyone's later changes to them. What its commands changed stays.",
                    checked = code,
                    onChange = { code = it },
                ) else Text("Files stay as they are now.", color = c.muted)
            }
        },
        confirmButton = { DangerButton("Go back") { onRewind(code) } },
        dismissButton = { QuietButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** While the agent's own menu is worked, over the chat. */
@Composable
fun RewindProgress(agent: String) = HerdrDialog(
    onDismissRequest = {},
    title = { Text("Rewinding") },
    text = { LoadingState("Going back in $agent") },
    confirmButton = {},
)
