package io.github.artemiuss.notes.updates

import android.content.Context
import android.content.Intent
import android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.artemiuss.notes.App
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Actions
import io.github.artemiuss.notes.ui.AppModel
import io.github.artemiuss.notes.ui.ButtonText
import io.github.artemiuss.notes.ui.Editors
import io.github.artemiuss.notes.ui.Message
import io.github.artemiuss.notes.ui.openAddress
import io.github.artemiuss.notes.ui.startOther
import io.github.artemiuss.notes.updates.SelfUpdate.Problem
import io.github.artemiuss.notes.updates.SelfUpdate.State
import io.github.artemiuss.notes.updatesStore
import kotlinx.coroutines.flow.first

// The same declarations are in src/noSelfUpdate for builds without all this.

internal const val SELF_UPDATE = true

internal fun installerFor(app: App): UpdateInstaller? = if (app.packageName != RELEASED_APP) null else SelfUpdate(
    phone = AndroidUpdatePhone(app),
    find = app.updates::look,
    download = { release, file, onProgress -> ApkDownload().download(release, file, onProgress) },
    directory = app.cacheDir.resolve("update"),
    saveTexts = { Editors.of(app).saveAll() },
    store = app.updatesStore,
    scope = app.appScope,
)

private val AppModel.selfUpdate get() = services.installer as? SelfUpdate

@Composable
internal fun UpdateButton(model: AppModel) {
    val update = model.selfUpdate
    if (update != null) Button(update::start) { ButtonText(R.string.update) }
}

/** Everything the user sees of an update. Nobody can type behind it, so Android may close the app at any time. */
@Composable
internal fun UpdateDialog(model: AppModel) {
    val update = model.selfUpdate ?: return
    val state by update.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleResumeEffect(update) {
        update.resumed()
        onPauseOrDispose {}
    }
    val current = state
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(current) {
        // Android shows its question only over an app that is on the screen.
        if (current !is State.Ready && (current !is State.Confirming || current.wasShown)) return@LaunchedEffect
        lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
        if (current is State.Confirming) {
            update.confirmationShown()
            model.start(context, current.screen)
        } else {
            update.install()
        }
    }
    if (current == State.Idle) return

    fun size(release: Release) = Formatter.formatShortFileSize(context, release.apk?.size ?: 0)
    val text = when (current) {
        State.Idle -> ""
        State.NotAllowed -> stringResource(R.string.update_not_allowed)
        State.Asking -> stringResource(R.string.updates_checking)
        is State.Metered -> stringResource(R.string.update_metered, current.release.version, size(current.release))
        is State.Downloading -> stringResource(R.string.update_downloading, current.release.version, size(current.release))
        is State.Ready, is State.Installing, State.Stopping -> stringResource(R.string.update_installing)
        is State.Confirming -> stringResource(R.string.update_confirming)
        is State.Failed -> stringResource(current.problem.text)
    }
    AlertDialog(
        onDismissRequest = update::cancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.update_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
                Text(text)
                when (current) {
                    is State.Downloading -> LinearProgressIndicator({ current.percent / 100f }, Modifier.fillMaxWidth())
                    State.Asking, is State.Ready, is State.Installing, State.Stopping -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {}
                }
            }
        },
        confirmButton = {
            // They wrap when the font is large.
            Actions {
                if (current != State.Stopping) TextButton(update::cancel) { ButtonText(if (current is State.Failed) R.string.update_close else R.string.cancel) }
                when (current) {
                    State.NotAllowed -> Button({
                        model.start(context, Intent(ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
                    }) { ButtonText(R.string.update_allow) }
                    is State.Metered -> Button(update::agreeToDownload) { ButtonText(R.string.update_download) }
                    is State.Confirming -> Button({ model.start(context, current.screen) }) { ButtonText(R.string.update_continue) }
                    is State.Failed -> {
                        TextButton({ openAddress(context, LATEST_RELEASE)?.let { model.show(Message(it)) } }) {
                            ButtonText(R.string.updates_open)
                        }
                        Button(update::start) { ButtonText(R.string.try_again) }
                    }
                    else -> {}
                }
            }
        },
    )
}

private const val LATEST_RELEASE = "https://github.com/artemiuss/notes-android/releases/latest"

private fun AppModel.start(context: Context, intent: Intent) {
    startOther(context, intent)?.let { show(Message(it)) }
}

private val Problem.text: Int
    @StringRes get() = when (this) {
        Problem.UNREACHABLE -> R.string.updates_unreachable
        Problem.LIMITED -> R.string.updates_limited
        Problem.UNREADABLE -> R.string.update_unreadable
        Problem.NOTHING_NEW -> R.string.updates_none
        Problem.NO_SPACE -> R.string.update_no_space
        Problem.WRONG_FILE -> R.string.update_wrong_file
        Problem.WRONG_KEY -> R.string.update_wrong_key
        Problem.NOT_SAVED -> R.string.update_not_saved
        Problem.DECLINED -> R.string.update_declined
        Problem.BLOCKED -> R.string.update_blocked
        Problem.INCOMPATIBLE -> R.string.update_incompatible
        Problem.REFUSED -> R.string.update_refused
    }
