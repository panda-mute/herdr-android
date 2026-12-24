package com.makefunstuff.herdr.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.makefunstuff.herdr.core.chat.AgentFind
import com.makefunstuff.herdr.ui.theme.Herdr

/**
 * The words being found in a chat, for the texts of one of its rows to mark. [here]: the row is the
 * match gone to, marked stronger. [bring]: the list has it in view, so the words in it come into view too
 * (a long reply shows where it says it, not where it ends). [item]: the match gone to, by its id, for a row of several.
 */
data class FindMark(val query: String, val here: Boolean = false, val bring: Boolean = false, val item: String? = null)

/** What the row's texts mark; null (almost always) leaves them as they are. */
val LocalFindMark = staticCompositionLocalOf<FindMark?> { null }

/** Whether [text] holds the words being found here. */
fun FindMark?.isIn(text: String): Boolean = this != null && AgentFind.ranges(text, query).isNotEmpty()

/** [text] with the words being found marked, stronger in the match gone to (the row, or its [item] with that id). */
@Composable
fun marked(text: AnnotatedString, item: String? = null): AnnotatedString {
    val find = LocalFindMark.current ?: return text
    val c = Herdr.colors
    val tint = c.accent.copy(alpha = if (find.here && (item == null || item == find.item)) 0.45f else 0.2f)
    return remember(text, find.query, tint) {
        val at = AgentFind.ranges(text.text, find.query)
        if (at.isEmpty()) text
        else AnnotatedString.Builder(text).apply { at.forEach { addStyle(SpanStyle(background = tint), it.first, it.last + 1) } }.toAnnotatedString()
    }
}

/**
 * A chat's text with the words being found marked; [first]: it has the row's first match, which it
 * brings into view once the list is there. Without a find it is a plain [Text].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FoundText(
    text: AnnotatedString,
    first: Boolean,
    modifier: Modifier = Modifier,
    style: TextStyle,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val find = LocalFindMark.current
    if (find == null || !first || !find.here) {
        Text(marked(text), modifier, style = style, color = color, maxLines = maxLines, softWrap = softWrap, overflow = overflow)
        return
    }
    val requester = remember { BringIntoViewRequester() }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val density = LocalDensity.current
    LaunchedEffect(find, layout) {
        val l = layout ?: return@LaunchedEffect
        if (!find.bring) return@LaunchedEffect
        val at = AgentFind.ranges(text.text, find.query).firstOrNull() ?: return@LaunchedEffect
        val box = l.getBoundingBox(at.first.coerceAtMost(l.layoutInput.text.length - 1))
        // Room around it: the composer floats over the list's end, and a line needs its neighbours.
        requester.bringIntoView(with(density) { Rect(box.left, box.top - 56.dp.toPx(), box.right, box.bottom + 176.dp.toPx()) })
    }
    Text(
        marked(text), modifier.bringIntoViewRequester(requester), style = style, color = color, maxLines = maxLines, softWrap = softWrap, overflow = overflow,
        onTextLayout = { layout = it },
    )
}
