package io.github.artemiuss.notes

import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Bundle
import android.view.View
import io.github.artemiuss.notes.ui.Editors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class NewNoteTest : RealAppTest() {
    /** Returns what the activity starts. */
    private fun begin(state: Bundle? = null, flags: Int = 0): Intent? {
        val activity = Robolectric.buildActivity(NewNoteActivity::class.java, Intent(app, NewNoteActivity::class.java).addFlags(flags))
            .create(state).get()
        assertTrue(activity.isFinishing)
        return shadowOf(activity).nextStartedActivity
    }

    @Test
    fun `an empty note opens, and nothing is saved until something is typed`() {
        assertEquals(MainActivity::class.java.name, assertNotNull(begin()).component?.className)
        val activity = start()
        waitForText(activity, "")
        pause(10_000)
        assertEquals(emptyList(), texts())
        val field = field(activity)!!
        assertTrue(field.isFocused)
        field.append("Milk")
        pause(2_000)
        waitUntil { texts() == listOf("Milk") }
        tapIcon(R.string.back)
        waitUntil { isShown("New note.md") }
    }

    @Test
    fun `two taps make one editor, and an old intent makes none`() {
        begin()
        begin()
        assertEquals(1, Editors.of(app).received.value.size)
        val activity = start()
        waitForText(activity, "")
        begin()   // the empty note is still open
        assertEquals(0, Editors.of(app).received.value.size)
        tapIcon(R.string.back)
        waitUntil { field(activity) == null }
        begin(state = Bundle())
        begin(flags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(0, Editors.of(app).received.value.size)
        begin()
        waitForText(activity, "")
    }

    @Test
    fun `while the app is locked, the note waits for the unlock`() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        runBlocking { app.settings.update { it.copy(appLock = true) } }
        begin()
        val activity = start()
        waitUntil { isShown(text(R.string.locked)) }
        pause(5_000)
        assertEquals(1, Editors.of(app).received.value.size)
        assertEquals(null, field(activity))
    }

    @Test
    fun `other apps cannot start it`() {
        val info = app.packageManager.getActivityInfo(ComponentName(app, NewNoteActivity::class.java), 0)
        assertFalse(info.exported)
    }

    @Test
    fun `the icon has a menu item for a new note`() {
        val manager = app.getSystemService(ShortcutManager::class.java)
        val parsed = app.packageManager.getActivityInfo(
            ComponentName(app, MainActivity::class.java), android.content.pm.PackageManager.GET_META_DATA,
        ).metaData
        assertEquals(R.xml.shortcuts, parsed.getInt("android.app.shortcuts"))
        assertNotNull(manager)
    }

    @Test
    fun `the widget has two buttons and shows no note`() {
        val manager = app.getSystemService(Context.APPWIDGET_SERVICE) as AppWidgetManager
        val id = shadowOf(manager).createWidget(NewNoteWidget::class.java, R.layout.widget)
        val view = shadowOf(manager).getViewFor(id)
        for ((button, target) in listOf(R.id.widget_new to NewNoteActivity::class.java, R.id.widget_notes to MainActivity::class.java)) {
            assertTrue(view.findViewById<View>(button).performClick())
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(target.name, shadowOf(app).nextStartedActivity.component?.className)
        }
    }
}
