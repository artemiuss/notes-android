package io.github.artemiuss.notes.ui

import android.app.Activity
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.artemiuss.notes.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** The phone's own unlock: fingerprint, face, PIN, pattern or password. */
interface ScreenLock {
    /** Whether the phone has a PIN, a pattern or a password. Without one there are no fingerprints either. */
    val isSet: Boolean

    /** The answer goes to [AppLock.answered], also if the activity was created again in the meantime. */
    fun ask(@StringRes title: Int)
}

/**
 * Whether the notes may be shown while [Settings.appLock] is on. There is one instance per process, so a new process
 * begins locked, and a rotation changes nothing. Used on the main thread only.
 */
class AppLock(
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    /** Runs the change that switches the lock on, and first hides what others see of the notes. */
    private val whileHidden: suspend (change: suspend () -> Unit) -> Unit = { it() },
    /** Goes on while the phone sleeps, and nobody can set it. */
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private enum class Question { UNLOCK, TURN_ON, TURN_OFF }

    var unlocked by mutableStateOf(false)
        private set

    private val failures = Channel<Unit>(Channel.CONFLATED)

    /** The setting could not be stored, so the lock is as it was before. */
    val notStored: Flow<Unit> = failures.receiveAsFlow()

    /** What the phone is asking about now. */
    private var question: Question? = null

    /** The question was asked since the app came to the front. After "Cancel", only the button asks again. */
    private var asked = false
    private var screens = 0
    private var leftAt: Long? = null

    /** An activity becomes visible. Returns true if this has locked the app. */
    fun cameBack(): Boolean {
        screens++
        val since = leftAt ?: return false
        leftAt = null
        // On old phones, the question is a screen of its own, and the app also comes back from there.
        if (question == null) asked = false
        if (!unlocked || now() - since <= MAX_AWAY) return false
        unlocked = false
        return true
    }

    /** An activity is not visible any more. While it is [recreated], for example by a rotation, nobody is away. */
    fun left(recreated: Boolean) {
        screens--
        if (screens == 0 && !recreated) leftAt = now()
    }

    /** The activity that asked is gone for good, and the answer with it. */
    fun forgetQuestion() {
        question = null
    }

    fun askOnce(screenLock: ScreenLock) {
        if (!asked) unlock(screenLock)
    }

    fun unlock(screenLock: ScreenLock) {
        asked = true
        question = Question.UNLOCK
        screenLock.ask(R.string.unlock_title)
    }

    /** Changes the setting after the user has unlocked the phone. */
    fun turn(on: Boolean, screenLock: ScreenLock) {
        question = if (on) Question.TURN_ON else Question.TURN_OFF
        screenLock.ask(if (on) R.string.lock_on_title else R.string.lock_off_title)
    }

    fun answered(agreed: Boolean) {
        val question = question
        this.question = null
        if (!agreed || question == null) return
        unlocked = true
        if (question != Question.UNLOCK) set(question == Question.TURN_ON)
    }

    /** The phone has no screen lock any more, so nobody could ever unlock the app. */
    fun giveUp() {
        unlocked = true
        set(false)
    }

    private fun set(on: Boolean) {
        val change: suspend () -> Unit = { if (!settings.update { it.copy(appLock = on) }) failures.trySend(Unit) }
        scope.launch { if (on) whileHidden(change) else change() }
    }

    companion object {
        const val MAX_AWAY = 60_000L
    }
}

/** Tells [lock] when the app comes and goes. */
@Composable
internal fun WatchLock(lock: AppLock, isOn: () -> Boolean) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lock, lifecycle, view) {
        val activity = view.context.activity()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // The screen still has the notes until the next composition, which must not be seen or read.
                // LockScreen makes it visible again.
                Lifecycle.Event.ON_START -> if (lock.cameBack() && isOn()) view.visibility = View.INVISIBLE
                Lifecycle.Event.ON_STOP -> lock.left(recreated = activity?.isChangingConfigurations == true)
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (activity?.isChangingConfigurations != true) lock.forgetQuestion()
        }
    }
}

/** For the switch in the settings. */
internal fun AppModel.turnLock(on: Boolean, lock: AppLock, screenLock: ScreenLock) = when {
    screenLock.isSet -> lock.turn(on, screenLock)
    on -> show(Message(R.string.message_no_screen_lock))
    else -> lock.giveUp()
}

/** Shown instead of the notes, which are not even composed. */
@Composable
internal fun LockScreen(model: AppModel, lock: AppLock, screenLock: ScreenLock) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.visibility = View.VISIBLE
        onDispose {}
    }
    fun ask(action: () -> Unit) {
        if (screenLock.isSet) return action()
        lock.giveUp()
        model.show(Message(R.string.message_lock_off))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, screenLock) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { ask { lock.askOnce(screenLock) } }
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp),
        Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        PlainIcon(R.drawable.ic_lock, Modifier.size(48.dp), MaterialTheme.colorScheme.primary)
        Text(
            stringResource(R.string.locked),
            Modifier.semantics { heading() },
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge,
        )
        Button({ ask { lock.unlock(screenLock) } }) { Text(stringResource(R.string.unlock)) }
    }
}

/**
 * Keeps the notes out of the overview of recent apps. Before Android 13 that is only possible together with a ban on
 * screenshots.
 */
internal fun Activity.hideInRecents(hide: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return setRecentsScreenshotEnabled(!hide)
    if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}
