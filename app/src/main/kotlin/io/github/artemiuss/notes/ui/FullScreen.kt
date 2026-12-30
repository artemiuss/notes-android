package io.github.artemiuss.notes.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.artemiuss.notes.R

/** Hides the bars of Android while this is on the screen. They come back for a moment after a swipe from the edge. */
@Composable
internal fun HideSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.activity()?.window ?: return@DisposableEffect onDispose {}
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** Not only "Back", because nothing on the screen would say that. */
@Composable
internal fun BoxScope.LeaveFullScreen(onLeave: () -> Unit) = Surface(
    Modifier.align(Alignment.TopEnd).padding(8.dp),
    shape = CircleShape,
    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.8f),
) { Box { IconAction(R.drawable.ic_full_screen_exit, stringResource(R.string.leave_full_screen), onLeave) } }
