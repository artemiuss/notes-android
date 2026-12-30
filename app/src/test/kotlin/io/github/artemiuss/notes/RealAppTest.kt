package io.github.artemiuss.notes

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.widget.EditText
import androidx.annotation.StringRes
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.artemiuss.notes.sync.Notes
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real App with its database, and the real activities. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = App::class, sdk = [36], qualifiers = "w411dp-h914dp-420dpi")
abstract class RealAppTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    val app get() = RuntimeEnvironment.getApplication() as App
    private val running = mutableListOf<ActivityController<MainActivity>>()

    @After
    fun end() {
        running.toList().forEach(::close)
    }

    fun start(state: Bundle? = null, intent: Intent = Intent(app, MainActivity::class.java)): ActivityController<MainActivity> {
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent)
        running += activity
        activity.create(state).start()
        if (state != null) activity.restoreInstanceState(state)
        activity.postCreate(state).resume().visible().topActivityResumed(true)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        return activity
    }

    /** The app goes to the background. Returns what Android keeps if it stops the process now. */
    fun leave(activity: ActivityController<MainActivity>): Bundle {
        val state = Bundle()
        activity.topActivityResumed(false).pause().stop().saveInstanceState(state)
        shadowOf(Looper.getMainLooper()).idle()
        return state
    }

    fun comeBack(activity: ActivityController<MainActivity>) {
        activity.restart().start().resume().topActivityResumed(true)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    fun close(activity: ActivityController<MainActivity>) {
        running -= activity
        if (activity.get().isDestroyed) return
        activity.close()
    }

    /** What another app or the share sheet does. */
    fun share(intent: Intent, state: Bundle? = null): Intent? {
        shadowOf(app).clearNextStartedActivities()
        val activity = Robolectric.buildActivity(ShareActivity::class.java, intent).create(state)
        check(activity.get().isFinishing) { "ShareActivity must not stay" }
        activity.destroy()
        return shadowOf(app).nextStartedActivity
    }

    /** The database does not work on the main thread. */
    fun <T> notes(block: Notes.() -> T): T = runBlocking(Dispatchers.IO) { app.notes.block() }
    fun texts(): List<String> = notes { list().map { bytes(it.text).decodeToString() }.sorted() }
    fun names(): List<String> = notes { list().map { it.name }.sorted() }

    fun text(@StringRes id: Int): String = app.getString(id)

    fun waitUntil(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    fun isShown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    fun tap(text: String) {
        waitUntil { isShown(text) }
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    fun tapIcon(@StringRes id: Int) {
        waitUntil { compose.onAllNodes(hasContentDescription(text(id))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(text(id)).performClick()
        compose.waitForIdle()
    }

    /** The text field on the screen, or null. */
    fun field(activity: ActivityController<MainActivity>): EditText? = activity.get().findViewById(R.id.note_text)

    fun waitForText(activity: ActivityController<MainActivity>, text: String) =
        waitUntil { field(activity)?.text?.toString() == text }

    fun pause(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        compose.waitForIdle()
    }
}
