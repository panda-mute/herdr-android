// Stand-in for app/…/ui/design/ChatListState.kt, which prepares messages between Android's frames. A
// scene doesn't scroll by hand: a plain list state shows the same.
package com.makefunstuff.herdr.ui.design

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
fun rememberChatListState(key: Any? = null): LazyListState = remember(key) { LazyListState() }
