package io.github.artemiuss.notes

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.text.SpannableString
import io.github.artemiuss.notes.ui.Editors
import io.github.artemiuss.notes.ui.FakeServices
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class ShareActivityTest : RealAppTest() {
    private fun send(text: String?, subject: String? = null) = Intent(app, ShareActivity::class.java)
        .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        .apply { if (subject != null) putExtra(Intent.EXTRA_SUBJECT, subject) }

    @Test
    fun `the app is in the share sheet for text`() {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(app.packageName)
        val found = app.packageManager.queryIntentActivities(intent, 0).single().activityInfo
        assertEquals(ShareActivity::class.java.name, found.name)
        assertTrue(app.packageManager.queryIntentActivities(Intent(intent).setType("image/png"), 0).isEmpty())
        // Its own task, which must not stay in the list of recent apps with the shared text in its intent.
        assertNull(found.taskAffinity)
        assertTrue(found.flags and android.content.pm.ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
    }

    @Test
    fun `a shared text becomes a note that is opened, with the subject as its name`() {
        val next = assertNotNull(share(send("https://example.com/a", "  A page:\n part 1/2 ")))
        assertEquals(MainActivity::class.java.name, next.component?.className)
        assertNull(next.extras, "the text travels through the memory of the app")
        waitUntil { texts() == listOf("https://example.com/a") }
        assertEquals(listOf("A page- part 1-2.md"), names())
        waitForText(start(), "https://example.com/a")
        pause(10_000)
        assertEquals(1, texts().size)
        tapIcon(R.string.back)
        waitUntil { isShown("A page- part 1-2.md") }
    }

    @Test
    fun `without a subject the note gets the name of a new note`() {
        share(send("one"))
        share(send("two", " \n "))
        waitUntil { names() == listOf("New note (2).md", "New note.md") }
    }

    @Test
    fun `a rotation does not save the text again`() {
        share(send("Milk"))
        val activity = start()
        waitForText(activity, "Milk")
        activity.recreate()
        waitForText(activity, "Milk")
        pause(10_000)
        assertEquals(listOf("Milk"), texts())
    }

    @Test
    fun `a stopped process brings back the note and does not save the text again`() {
        share(send("Milk"))
        val first = start()
        waitForText(first, "Milk")
        val state = leave(first)
        close(first)
        // A new process does not know the old sessions.
        Editors.of(FakeServices(CoroutineScope(Dispatchers.Default)))
        waitForText(start(state), "Milk")
        pause(10_000)
        assertEquals(listOf("Milk"), texts())
        // One Back to the list, so there is no second editor.
        tapIcon(R.string.back)
        waitUntil { isShown("New note.md") }
    }

    @Test
    fun `opening the share activity from the recent apps does not save the text again`() {
        share(send("Milk"))
        waitUntil { texts() == listOf("Milk") }
        assertNotNull(share(send("Milk").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        assertNotNull(share(send("Milk"), Bundle()))
        pause(10_000)
        assertEquals(listOf("Milk"), texts())
        assertEquals(1, Editors.of(app).received.value.size)
    }

    @Test
    fun `the main activity ignores what is in an intent`() {
        val intent = send("Milk").setClass(app, MainActivity::class.java)
        val activity = start(intent = intent)
        repeat(2) { activity.newIntent(intent) }
        pause(10_000)
        assertEquals(emptyList(), texts())
        assertEquals(emptyList(), Editors.of(app).received.value)
    }

    @Test
    fun `a share into the open app keeps the open note and its unsaved text`() {
        val open = notes { create("Open.md", "old".encodeToByteArray()) }
        val activity = start()
        tap("Open.md")
        waitForText(activity, "old")
        field(activity)!!.append(" and new")
        share(send("first"))
        share(send("second"))
        waitUntil { Editors.of(app).received.value.isEmpty() }
        waitForText(activity, "second")
        field(activity)!!.append("!")
        tapIcon(R.string.back)
        tap(text(R.string.save))
        waitForText(activity, "first")
        tapIcon(R.string.back)   // a shared text needs no question
        waitForText(activity, "old and new")
        tapIcon(R.string.back)
        tap(text(R.string.save))
        waitUntil { texts() == listOf("first", "old and new", "second!") }
        assertEquals("old and new", notes { open(open.id)!!.bytes.decodeToString() })
    }

    @Test
    fun `a share while the app is in the background is opened when it comes back`() {
        val activity = start()
        waitUntil { isShown(text(R.string.no_notes)) }
        leave(activity)
        share(send("Milk"))
        waitUntil { texts() == listOf("Milk") }
        comeBack(activity)
        waitForText(activity, "Milk")
        assertEquals(1, texts().size)
    }

    /** A class that only the other app has. */
    private class Foreign : Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(parcel: Parcel, flags: Int) = Unit
    }

    /** As it arrives from another process: nothing in the extras has been read yet, and [Foreign] is unknown. */
    private fun Intent.sent(): Intent {
        val parcel = Parcel.obtain()
        writeToParcel(parcel, 0)
        val name = Foreign::class.java.name
        // The name of the class is in there as bytes. One of the same length keeps the rest in its place.
        val bytes = String(parcel.marshall(), Charsets.ISO_8859_1).replace(name, "X".repeat(name.length)).toByteArray(Charsets.ISO_8859_1)
        parcel.recycle()
        val received = Parcel.obtain()
        received.unmarshall(bytes, 0, bytes.size)
        received.setDataPosition(0)
        return Intent.CREATOR.createFromParcel(received).also { received.recycle() }
    }

    @Test
    @Config(sdk = [28, 36])
    fun `an intent without a usable text saves nothing and says so`() {
        val intents = listOf(
            send(null),
            send(""),
            send(" \n"),
            send(null, "Only a subject"),
            send(null).putExtra(Intent.EXTRA_TEXT, 42),
            send(null).putExtra(Intent.EXTRA_TEXT, arrayListOf("a")),
            send(null).putExtra(Intent.EXTRA_STREAM, Uri.parse("content://x/y")),
            send(null).putExtra(Intent.EXTRA_TEXT, Foreign()),
            send("text").setAction(Intent.ACTION_VIEW),
            Intent(app, ShareActivity::class.java),
        )
        for ((index, intent) in intents.withIndex()) {
            ShadowToast.reset()
            assertNull(share(intent.sent()), "intent $index")
            assertEquals(text(R.string.received_empty), ShadowToast.getTextOfLatestToast(), "intent $index")
        }
        pause(10_000)
        assertEquals(emptyList(), texts())
    }

    @Test
    fun `other extras do no harm`() {
        share(send("Milk").putExtra("other", Foreign()).putExtra(Intent.EXTRA_SUBJECT, 7).sent())
        share(send(null).putExtra(Intent.EXTRA_TEXT, SpannableString("Bread") as CharSequence).sent())
        waitUntil { texts() == listOf("Bread", "Milk") }
        assertEquals(listOf("New note (2).md", "New note.md"), names())
    }

    @Test
    fun `line breaks become those of a new note, and nothing else changes`() {
        share(send("  a\r\nb\n\tc \n\n"))
        waitUntil { texts() == listOf("  a\nb\n\tc \n\n") }
    }

    @Test
    fun `a very long text and a very long subject are saved`() {
        val long = "жук ".repeat(100_000)
        share(send(long, "😀".repeat(300)))
        waitUntil { texts() == listOf(long) }
        assertEquals("😀".repeat(50) + ".md", names().single())
        waitForText(start(), long)
    }
}
