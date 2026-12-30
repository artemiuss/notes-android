package io.github.artemiuss.notes.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.updates.Check
import io.github.artemiuss.notes.updates.Release
import io.github.artemiuss.notes.updates.UpdateButton
import io.github.artemiuss.notes.updates.UpdateSource
import io.github.artemiuss.notes.updates.Updates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Lives as long as the settings are open, because an answer from yesterday would be misleading. */
internal class UpdateViewModel(private val updates: Updates) : ViewModel() {
    data class State(val running: Boolean = false, val result: Check? = null)

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    fun check() {
        if (state.value.running) return
        mutableState.value = State(running = true)
        viewModelScope.launch { mutableState.value = State(result = updates.check()) }
    }
}

@Composable
internal fun UpdateSettings(model: AppModel, settings: Settings) {
    val updates = model.services.updates
    if (updates.source == UpdateSource.STORE) return
    if (updates.source == UpdateSource.OWNER) {
        Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.Center) {
            Text(stringResource(R.string.updates), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.updates_own_build),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }
    val check = viewModel { UpdateViewModel(updates) }
    val state by check.state.collectAsStateWithLifecycle()
    val result = state.result
    val text = when {
        state.running -> stringResource(R.string.updates_checking)
        result == null -> stringResource(R.string.updates_check_explanation)
        else -> when (result) {
            is Check.Newer -> stringResource(R.string.updates_found, result.release.version)
            Check.UpToDate -> stringResource(R.string.updates_none)
            Check.Unreachable -> stringResource(R.string.updates_unreachable)
            Check.Limited -> stringResource(R.string.updates_limited)
            Check.Unreadable -> stringResource(R.string.updates_unreadable)
        }
    }
    // Screen readers say the answer, which comes a moment after the tap.
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        ActionRow(stringResource(R.string.updates_check), text, check::check)
        if (result is Check.Newer) {
            val context = LocalContext.current
            FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                if (result.release.apk != null) UpdateButton(model)
                OutlinedButton({ model.open(context, result.release) }) { ButtonText(R.string.updates_open) }
            }
        }
    }
    ExplainedSwitchRow(R.string.updates_daily, R.string.updates_daily_explanation, settings.dailyCheck) { on ->
        model.changeSettings { it.copy(dailyCheck = on) }
    }
}

/** What the daily check has found. */
@Composable
internal fun UpdateBanner(model: AppModel, release: Release) {
    val context = LocalContext.current
    // The notice keeps only the name of the release. The look at GitHub before the update shows whether it has a file.
    Banner(R.drawable.ic_info, stringResource(R.string.updates_found, release.version)) {
        BannerButton(R.string.got_it) { model.updateSeen(release) }
        BannerButton(R.string.updates_open) {
            model.updateSeen(release)
            model.open(context, release)
        }
        UpdateButton(model)
    }
}

private fun AppModel.open(context: Context, release: Release) {
    openAddress(context, release.page)?.let { show(Message(it)) }
}
