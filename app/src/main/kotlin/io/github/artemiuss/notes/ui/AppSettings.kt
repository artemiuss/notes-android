package io.github.artemiuss.notes.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings.ACTION_APP_LOCALE_SETTINGS
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.artemiuss.notes.R

/** The settings that are neither about the text nor about the lists. */
@Composable
internal fun BehaviourSettings(model: AppModel, settings: Settings, onAppLock: (Boolean) -> Unit) {
    ExplainedSwitchRow(R.string.app_lock, R.string.app_lock_explanation, settings.appLock, onAppLock)
    ExplainedSwitchRow(R.string.open_last, R.string.open_last_explanation, settings.openLast) { on ->
        model.changeSettings { it.copy(openLast = on) }
    }
    ExplainedSwitchRow(R.string.confirm_changes, R.string.confirm_changes_explanation, settings.confirmChanges) { on ->
        model.changeSettings { it.copy(confirmChanges = on) }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val context = LocalContext.current
        ActionRow(stringResource(R.string.language), stringResource(R.string.language_explanation)) {
            model.start(context, Intent(ACTION_APP_LOCALE_SETTINGS, "package:${context.packageName}".toUri()))
        }
    }
}

@Composable
internal fun AboutApp(model: AppModel) {
    val context = LocalContext.current
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.Center) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.bodyLarge)
        Explanation(stringResource(R.string.version, version))
    }
    ActionRow(stringResource(R.string.source_code), SOURCE_CODE.removePrefix("https://")) {
        model.start(context, Intent(Intent.ACTION_VIEW, SOURCE_CODE.toUri()))
    }
}

private const val SOURCE_CODE = "https://github.com/artemiuss/notes-android"

private fun AppModel.start(context: Context, intent: Intent) {
    startOther(context, intent)?.let { show(Message(it)) }
}

/**
 * Makes the whole row a switch. Compose tells about a turned switch by an event that TalkBack 16.0 does not read out, but it
 * does read out a changed description of the state. The words are those that Compose itself uses, in all languages.
 */
@SuppressLint("PrivateResource")
@Composable
internal fun Modifier.switch(on: Boolean, onChange: (Boolean) -> Unit): Modifier {
    val state = stringResource(if (on) androidx.compose.ui.R.string.state_on else androidx.compose.ui.R.string.state_off)
    return toggleable(on, role = Role.Switch, onValueChange = onChange).semantics { stateDescription = state }
}

@Composable
internal fun ExplainedSwitchRow(@StringRes label: Int, @StringRes text: Int, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().switch(on, onChange)
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp),
    Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
        Explanation(stringResource(text))
    }
    Switch(on, onCheckedChange = null)
}

@Composable
private fun Explanation(text: String) =
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
