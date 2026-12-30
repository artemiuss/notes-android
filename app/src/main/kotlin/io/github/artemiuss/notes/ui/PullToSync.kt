package io.github.artemiuss.notes.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.artemiuss.notes.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pulling [content] down starts a sync. The indicator is only for a run that the user pulled for: others start after
 * every edit. [content] must be scrollable, but may be shorter than the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PullToSync(
    model: AppModel,
    onConnect: (onlySignIn: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val sync = model.services.sync
    val connection = model.services.connection
    var pulled by rememberSaveable { mutableStateOf(false) }
    // When the run before the pull ended. Another time means that a run has ended since, however short it was.
    var before by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(pulled) {
        if (!pulled) return@LaunchedEffect
        delay(MIN_SHOWN)
        withTimeoutOrNull(MAX_START) { sync.status.first { it.running || it.lastRunAt != before } }
        sync.status.first { !it.running }
        pulled = false
    }
    PullToRefreshBox(
        pulled,
        {
            if (connection.state.value.folder == null) {
                model.show(Message(R.string.message_connect_first, action = R.string.connect_short) { onConnect(false) })
            } else {
                before = sync.status.value.lastRunAt
                pulled = true
                sync.syncNow()
            }
        },
        modifier.fillMaxSize(),
        enabled = enabled,
        content = content,
    )
}

/** Long enough to be seen. */
private const val MIN_SHOWN = 400L

/** A run that has not started after this time does not start. */
private const val MAX_START = 3_000L
