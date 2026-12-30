package io.github.artemiuss.notes

import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import org.xmlpull.v1.XmlPullParser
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
        waitUntil { Editors.of(app).received.value.isEmpty() }
        pause(1_000)
        tapIcon(R.string.back)
        waitUntil { field(activity) == null }
        waitUntil { isShown(text(R.string.app_name)) }
        begin(state = Bundle())
        begin(flags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(0, Editors.of(app).received.value.size)
        begin()
        waitForText(activity, "")
    }

    @Test
    fun `an empty note below another one is not enough`() {
        begin()
        val activity = start()
        waitForText(activity, "")
        leave(activity)
        share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Shared"))
        comeBack(activity)
        waitForText(activity, "Shared")
        leave(activity)
        begin()
        comeBack(activity)
        waitForText(activity, "")
        assertEquals(listOf("Shared"), texts())
    }

    @Test
    fun `an empty note that is just being closed is not enough`() {
        begin()
        val activity = start()
        waitForText(activity, "")
        compose.mainClock.autoAdvance = false
        activity.get().onBackPressedDispatcher.onBackPressed()
        compose.mainClock.advanceTimeBy(300)
        leave(activity)
        begin()
        activity.restart().start().resume().topActivityResumed(true)
        compose.mainClock.autoAdvance = true
        pause(3_000)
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
        val data = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), PackageManager.GET_META_DATA).metaData
        val android = "http://schemas.android.com/apk/res/android"
        val targets = mutableListOf<ComponentName>()
        app.resources.getXml(data.getInt("android.app.shortcuts")).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) if (xml.eventType == XmlPullParser.START_TAG && xml.name == "intent") {
                targets += ComponentName(app.getString(xml.getAttributeResourceValue(android, "targetPackage", 0)), xml.getAttributeValue(android, "targetClass"))
            }
        }
        assertEquals(listOf(ComponentName(app, NewNoteActivity::class.java)), targets)
        app.packageManager.getActivityInfo(targets.single(), 0)   // fails if it is not in the manifest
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
