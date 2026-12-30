package io.github.artemiuss.notes.ui

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.note
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app lock with a fake prompt. PhoneScreenLockTest has the one of the phone. */
@RunWith(RobolectricTestRunner::class)
class AppLockTest : AppTest() {
    /** Everything that TalkBack could read, in all windows. */
    private fun readable(): Set<String> {
        val nodes = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        return nodes.flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
        }.toSet()
    }

    private fun assertLocked() {
        waitUntil { isShown(text(R.string.unlock)) && screenLock.questions.isNotEmpty() }
        assertEquals(setOf(text(R.string.locked), text(R.string.unlock)), readable())
        scenario.onActivity {
            assertNull(it.findViewById<View>(R.id.note_text))
            assertEquals(View.VISIBLE, content(it).visibility)
        }
    }

    private fun content(activity: Activity): View {
        var view: View = activity.findViewById(android.R.id.content)
        // The view of Compose itself, inside its container.
        while (view is ViewGroup && view.childCount > 0 && !view.javaClass.simpleName.startsWith("AndroidComposeView")) {
            view = view.getChildAt(0)
        }
        return view
    }

    private fun answer(agreed: Boolean) {
        scenario.onActivity { lock.answered(agreed) }
        compose.waitForIdle()
    }

    private fun editors() = Editors.of(services)
    private fun turnOn() = runBlocking { settings.update { it.copy(appLock = true) } }
    private fun isOn() = runBlocking { settings.settings.first() }.appLock

    private fun startUnlocked() {
        services.fill()
        turnOn()
        start()
        waitUntil { screenLock.questions.size == 1 }
        answer(true)
        waitFor("Book list.md")
    }

    private fun away(millis: Long) {
        scenario.moveToState(Lifecycle.State.CREATED)
        elapsed += millis
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun rotate() {
        scenario.recreate()
        show()
        compose.waitForIdle()
    }

    @Test
    fun `a new process shows nothing before the unlock`() {
        services.fill()
        turnOn()
        start()
        assertLocked()
        assertEquals(listOf(R.string.unlock_title), screenLock.questions)
        answer(true)
        waitFor("Book list.md")
        assertFalse(isShown(text(R.string.unlock)))
    }

    @Test
    fun `without the setting nothing is asked`() {
        services.fill()
        start()
        waitFor("Book list.md")
        away(AppLock.MAX_AWAY * 100)
        waitFor("Book list.md")
        assertEquals(emptyList(), screenLock.questions)
    }

    @Test
    fun `after Cancel only the button asks again, also after a rotation`() {
        services.fill()
        turnOn()
        start()
        assertLocked()
        answer(false)
        rotate()
        assertLocked()
        assertEquals(1, screenLock.questions.size)
        tap(R.string.unlock)
        assertEquals(2, screenLock.questions.size)
        answer(true)
        waitFor("Book list.md")
    }

    @Test
    fun `a rotation while the phone asks does not ask again, and the answer still counts`() {
        services.fill()
        turnOn()
        start()
        assertLocked()
        rotate()
        assertLocked()
        assertEquals(1, screenLock.questions.size)
        answer(true)
        waitFor("Book list.md")
    }

    @Test
    fun `coming back asks again only after more than a minute`() {
        startUnlocked()
        away(AppLock.MAX_AWAY)
        waitFor("Book list.md")
        away(AppLock.MAX_AWAY)
        waitFor("Book list.md")
        assertEquals(1, screenLock.questions.size)
        away(AppLock.MAX_AWAY + 1)
        assertLocked()
        assertEquals(2, screenLock.questions.size)
    }

    @Test
    fun `an app that was locked when it was left asks by itself when it comes back`() {
        services.fill()
        turnOn()
        start()
        assertLocked()
        answer(false)
        away(10)
        assertLocked()
        assertEquals(2, screenLock.questions.size)
    }

    @Test
    fun `the time in front and rotations do not count as away`() {
        startUnlocked()
        away(10)
        elapsed += AppLock.MAX_AWAY * 10
        rotate()
        waitFor("Book list.md")
        elapsed += AppLock.MAX_AWAY * 10
        away(10)
        waitFor("Book list.md")
        assertEquals(1, screenLock.questions.size)
    }

    @Test
    fun `the notes are hidden before the first frame after coming back`() {
        startUnlocked()
        val seen = mutableListOf<Int>()
        scenario.onActivity { activity ->
            val view = content(activity)
            activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) seen += view.visibility
            })
        }
        seen.clear()
        away(10)
        away(AppLock.MAX_AWAY + 1)
        assertEquals(listOf(View.VISIBLE, View.INVISIBLE), seen)
        assertLocked()
    }

    @Test
    fun `unsaved text, the cursor and an open dialog survive the lock but are not visible`() {
        startUnlocked()
        services.storage.diskFull = true
        tap("Lentil soup.md")
        field {
            it.append(" secret")
            it.setSelection(5)
        }
        tapIcon(R.string.more_options)
        tap(R.string.rename)
        waitFor(text(R.string.cancel))
        away(AppLock.MAX_AWAY + 1)
        assertLocked()
        rotate()
        assertLocked()
        answer(true)
        tap(R.string.cancel)
        field {
            assertEquals(Samples.SOUP_TEXT + " secret", it.text.toString())
            assertEquals(5, it.selectionStart)
        }
        services.storage.diskFull = false
        tap(R.string.try_again)
        waitUntil { texts()["Lentil soup.md"] == Samples.SOUP_TEXT + " secret" }
        // The screens before the lock are still there.
        tapIcon(R.string.back)
        tap(R.string.save)
        waitFor("Book list.md")
    }

    @Test
    fun `saving and sync go on while the app is locked`() {
        startUnlocked()
        services.storage.diskFull = true
        tap("Lentil soup.md")
        field { it.append("!") }
        away(AppLock.MAX_AWAY + 1)
        assertLocked()
        services.storage.diskFull = false
        services.note("new", "From Drive.md", "text", "2026-12-29T14:18:20Z")
        waitUntil {
            pause(1_000)
            texts()["Lentil soup.md"] == Samples.SOUP_TEXT + "!"
        }
        assertLocked()
        answer(true)
        tapIcon(R.string.back)
        tap(R.string.save)
        waitFor("From Drive.md")
    }

    @Test
    fun `Back on the lock screen leaves the app and not the open note`() {
        startUnlocked()
        tap("Lentil soup.md")
        field { }
        away(AppLock.MAX_AWAY + 1)
        assertLocked()
        scenario.onActivity {
            it.onBackPressedDispatcher.onBackPressed()
            assertTrue(it.isFinishing)
        }
    }

    @Test
    fun `a text shared while the app is locked is saved at once and opened after the unlock`() {
        services.fill()
        turnOn()
        start()
        assertLocked()
        scenario.onActivity { editors().receive("Shared", "from the browser") }
        waitUntil { texts()["Shared.md"] == "from the browser" }
        assertLocked()
        answer(true)
        waitUntil { editors().received.value.isEmpty() }
        field { assertEquals("from the browser", it.text.toString()) }
        tapIcon(R.string.back)
        waitFor("Book list.md")
        assertEquals(1, texts().values.count { it == "from the browser" })
    }

    @Test
    fun `a shared text that cannot be saved is reported and saved later`() {
        services.fill()
        turnOn()
        start()
        assertLocked()
        services.storage.diskFull = true
        var failures = 0
        scenario.onActivity { editors().receive("Shared", "only here") { failures++ } }
        waitUntil { failures == 1 }
        services.storage.diskFull = false
        pause(60_000)
        waitUntil { texts()["Shared.md"] == "only here" }
        assertEquals(1, failures)
    }

    // --- the switch ----------------------------------------------------------------------------------------------

    private fun settingsScreen() {
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.app_lock)).performScrollTo()
    }

    private fun isSecure(): Boolean {
        var secure = false
        scenario.onActivity { secure = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
        return secure
    }

    @Test
    @Config(sdk = [28])
    fun `the switch works only after the unlock, in both directions`() {
        services.fill()
        start()
        settingsScreen()
        assertFalse(isSecure())
        tap(R.string.app_lock)
        assertEquals(listOf(R.string.lock_on_title), screenLock.questions)
        answer(false)
        assertFalse(isOn())
        tap(R.string.app_lock)
        rotate()
        answer(true)
        waitUntil { isOn() }
        waitUntil {
            compose.waitForIdle()
            isSecure()
        }
        assertFalse(isShown(text(R.string.unlock)), "who has just unlocked is not asked again")
        tap(R.string.app_lock)
        assertEquals(R.string.lock_off_title, screenLock.questions.last())
        answer(false)
        assertTrue(isOn())
        tap(R.string.app_lock)
        answer(true)
        waitUntil {
            compose.waitForIdle()
            !isOn() && !isSecure()
        }
        assertEquals(4, screenLock.questions.size)
    }

    @Test
    fun `lost settings are reported after the unlock, until the user has seen it`() {
        runBlocking { settings.update { it.copy(appLock = true, lost = true) } }
        start()
        waitFor(text(R.string.locked))
        assertFalse(isShown(text(R.string.message_settings_lost)))
        lock.answered(true)
        waitFor(text(R.string.message_settings_lost))
        assertTrue(runBlocking { settings.settings.first() }.lost)
        tap(R.string.got_it)
        waitUntil { runBlocking { !settings.settings.first().lost } }
        assertTrue(isOn())
    }

    @Test
    fun `without a screen lock the switch explains that`() {
        screenLock.isSet = false
        start()
        settingsScreen()
        tap(R.string.app_lock)
        waitFor(text(R.string.message_no_screen_lock))
        assertFalse(isOn())
        assertEquals(emptyList(), screenLock.questions)
    }

    @Test
    fun `if the screen lock was removed, the app opens and says that the lock is off`() {
        services.fill()
        turnOn()
        screenLock.isSet = false
        start()
        waitFor("Book list.md")
        waitFor(text(R.string.message_lock_off))
        waitUntil { !isOn() }
        assertEquals(emptyList(), screenLock.questions)
    }

    @Test
    fun `if the screen lock is removed while the app is locked, the button opens it`() {
        services.fill()
        turnOn()
        start()
        assertLocked()
        answer(false)
        screenLock.isSet = false
        tap(R.string.unlock)
        waitFor("Book list.md")
        waitUntil { !isOn() }
    }
}
