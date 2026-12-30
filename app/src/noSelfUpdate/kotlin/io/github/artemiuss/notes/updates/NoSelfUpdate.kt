package io.github.artemiuss.notes.updates

import androidx.compose.runtime.Composable
import io.github.artemiuss.notes.App
import io.github.artemiuss.notes.ui.AppModel

// A build that cannot update itself. The same declarations are in src/selfUpdate.

internal const val SELF_UPDATE = false

@Suppress("UNUSED_PARAMETER")
internal fun installerFor(app: App): UpdateInstaller? = null

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun UpdateButton(model: AppModel) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun UpdateDialog(model: AppModel) = Unit
