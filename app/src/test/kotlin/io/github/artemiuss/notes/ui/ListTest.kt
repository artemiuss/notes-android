package io.github.artemiuss.notes.ui

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.delete
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.note
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Search, pins, sharing a note, the last note and the entries at the end of the settings. */
@RunWith(RobolectricTestRunner::class)
class ListTest : AppTest() {
    private val any = SemanticsMatcher("any") { true }

    private fun shown() = compose.onAllNodes(any, useUnmergedTree = true).fetchSemanticsNodes()
        .sortedBy { it.positionInRoot.y }
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }

    private fun names(): List<String> {
        val names = services.notes.list().map { it.name }
        return shown().map { it.text }.filter { it in names }
    }

    private fun search(query: String) {
        if (compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty()) tapIcon(R.string.search)
        compose.onNode(hasSetTextAction()).performTextReplacement(query)
    }

    private fun longTap(name: String, item: Int) {
        node(name).performTouchInput { longClick() }
        tap(item)
    }

    private fun current(): Settings {
        compose.waitForIdle()
        return runBlocking { settings.settings.first() }
    }

    // --- search --------------------------------------------------------------------------------------------------

    @Test
    fun `matches in names come first, each group in the order of the list, whatever is pinned`() {
        services.note("text-new", "One.md", "about soup", "2026-12-05T00:00:00Z")
        services.note("name-old", "Soup A.md", "", "2026-12-01T00:00:00Z")
        services.note("text-old", "Two.md", "Soup again", "2026-12-02T00:00:00Z")
        services.note("name-new", "Fish soup.md", "soup too", "2026-12-04T00:00:00Z")
        services.note("none", "Bread.md", "flour", "2026-12-06T00:00:00Z")
        runBlocking { settings.update { it.copy(pinned = setOf("text-old", "none")) } }
        start()
        search("SOUP")
        waitUntil { names() == listOf("Fish soup.md", "Soup A.md", "One.md", "Two.md") }
    }

    @Test
    fun `the match is highlighted in the name and in the excerpt`() {
        services.note("1", "План огорода.md", "За домом огород и сад", "2026-12-05T00:00:00Z")
        start()
        search("ОГОРОД")
        fun highlighted() = shown().filter { it.spanStyles.isNotEmpty() }
            .map { text -> text.text to text.spanStyles.map { text.text.substring(it.start, it.end) } }
        waitUntil {
            highlighted() == listOf(
                "План огорода.md" to listOf("огород"),
                "За домом огород и сад" to listOf("огород"),
            )
        }
        tapIcon(R.string.close_search)
        waitUntil { names().isNotEmpty() && highlighted().isEmpty() }
    }

    // --- pins ----------------------------------------------------------------------------------------------------

    @Test
    fun `pinned notes come first in the order of the list, and the note itself does not change`() {
        services.note("a", "A.md", "", "2026-12-01T00:00:00Z")
        services.note("b", "B.md", "", "2026-12-02T00:00:00Z")
        services.note("c", "C.md", "", "2026-12-03T00:00:00Z")
        val before = services.notes.list()
        start()
        waitFor("C.md")
        assertEquals(listOf("C.md", "B.md", "A.md"), names())
        longTap("A.md", R.string.pin)
        waitUntil { names() == listOf("A.md", "C.md", "B.md") }
        longTap("B.md", R.string.pin)
        waitUntil { names() == listOf("B.md", "A.md", "C.md") }
        assertEquals(2, compose.onAllNodes(hasContentDescription(text(R.string.pinned)), useUnmergedTree = true).fetchSemanticsNodes().size)
        longTap("B.md", R.string.unpin)
        waitUntil { names() == listOf("A.md", "C.md", "B.md") }
        assertEquals(before, services.notes.list())
        assertEquals(0, services.sync.changes)
    }

    @Test
    fun `a note pinned at the top of a long list is visible at once`() {
        repeat(40) { services.note("$it", "Note $it.md", "", "2026-12-01T00:00:%02dZ".format(59 - it)) }
        start()
        longTap("Note 3.md", R.string.pin)
        waitUntil { names().firstOrNull() == "Note 3.md" }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        waitFor("Note 32.md")
        val before = names()
        longTap("Note 32.md", R.string.pin)
        waitUntil { "32" in current().pinned }
        compose.waitForIdle()
        assertFalse("Note 3.md" in names(), "the list keeps its place, ${before.first()}")
    }

    @Test
    fun `pins of notes that are gone are dropped with the next change`() {
        services.note("a", "A.md", "", "2026-12-01T00:00:00Z")
        services.note("b", "B.md", "", "2026-12-02T00:00:00Z")
        runBlocking { settings.update { it.copy(pinned = setOf("a", "gone")) } }
        start()
        waitFor("A.md")
        assertEquals(setOf("a", "gone"), current().pinned)
        longTap("B.md", R.string.pin)
        waitUntil { current().pinned == setOf("a", "b") }
    }

    @Test
    fun `a note that comes back from the trash is still pinned`() {
        services.fill()
        runBlocking { settings.update { it.copy(pinned = setOf(Samples.SOUP)) } }
        start()
        waitFor("Lentil soup.md")
        services.notes.delete(Samples.SOUP)
        longTap("Book list.md", R.string.pin)
        waitUntil { current().pinned.size == 2 }
        assertTrue(Samples.SOUP in current().pinned)
    }

    // --- sharing a note ------------------------------------------------------------------------------------------

    /** The intent for the other app, or null if none was sent. */
    private fun sent(): Intent? {
        compose.waitForIdle()
        val chooser = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity ?: return null
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        return chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
    }

    private fun waitForSent(): Intent {
        var intent: Intent? = null
        waitUntil { sent()?.let { intent = it } != null }
        return intent!!
    }

    @Test
    fun `the editor shares what was typed a moment ago`() {
        services.fill()
        start()
        tap("Lentil soup.md")
        field { it.append("!") }
        tapIcon(R.string.more_options)
        tap(R.string.share)
        val intent = waitForSent()
        assertEquals("text/plain", intent.type)
        assertEquals(Samples.SOUP_TEXT + "!", intent.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("Lentil soup.md", intent.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    @Test
    fun `the list shares the stored text, or a newer one that could not be saved`() {
        services.fill()
        services.note("crlf", "Windows.md", "a\r\nb", "2026-12-29T10:00:00Z")
        start()
        longTap("Windows.md", R.string.share)
        assertEquals("a\nb", waitForSent().getStringExtra(Intent.EXTRA_TEXT))
        services.storage.diskFull = true
        tap("Lentil soup.md")
        field { it.append("!") }
        tapIcon(R.string.back)
        tap(R.string.save)
        longTap("Lentil soup.md", R.string.share)
        assertEquals(Samples.SOUP_TEXT + "!", waitForSent().getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun `an empty, a damaged and a very long text are not sent but explained`() {
        services.note("empty", "Empty.md", "", "2026-12-29T10:00:00Z")
        services.note("long", "Long.md", "ж".repeat(200_000), "2026-12-29T10:00:00Z")
        val damaged = services.note("damaged", "Damaged.md", "x", "2026-12-29T10:00:00Z")
        services.storage.texts.remove(damaged.text)
        start()
        longTap("Empty.md", R.string.share)
        waitFor(text(R.string.share_empty))
        longTap("Long.md", R.string.share)
        waitFor(text(R.string.share_too_long))
        longTap("Damaged.md", R.string.share)
        waitFor(text(R.string.message_failed))
        assertNull(sent())
    }

    @Test
    fun `the largest text that is sent fits into a transaction together with its copy`() {
        services.note("latin", "Latin.md", "x".repeat(140_000), "2026-12-29T10:00:00Z")
        services.note("cyrillic", "Cyrillic.md", "ж".repeat(100_000), "2026-12-29T10:00:00Z")
        start()
        for (name in listOf("Latin.md", "Cyrillic.md")) {
            longTap(name, R.string.share)
            assertNotNull(waitForSent().getStringExtra(Intent.EXTRA_TEXT))
        }
    }

    @Test
    @Config(sdk = [29])
    fun `before Android 11 the copy takes two bytes for a character`() {
        services.note("n", "Latin.md", "x".repeat(140_000), "2026-12-29T10:00:00Z")
        start()
        longTap("Latin.md", R.string.share)
        waitFor(text(R.string.share_too_long))
        assertNull(sent())
    }

    // --- the last note -------------------------------------------------------------------------------------------

    /** The app is closed and opened again from the launcher. */
    private fun startAgain() {
        scenario.close()
        start()
        compose.waitForIdle()
    }

    private fun openLast() = runBlocking { settings.update { it.copy(openLast = true) } }
    private fun isEditorShown(): Boolean {
        var shown = false
        compose.waitForIdle()   // the field is attached by the next layout
        scenario.onActivity { shown = it.findViewById<View>(R.id.note_text) != null }
        return shown
    }

    @Test
    fun `the note that was open is opened again, and Back leads to the list`() {
        services.fill()
        openLast()
        start()
        tap("Lentil soup.md")
        waitUntil { current().lastNote == Samples.SOUP }
        startAgain()
        waitUntil { isEditorShown() }
        field { assertEquals(Samples.SOUP_TEXT, it.text.toString()) }
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Book list.md")
        waitUntil { current().lastNote == null }
        startAgain()
        waitFor("Book list.md")
        assertFalse(isEditorShown())
    }

    @Test
    fun `a rotation does not open the last note a second time`() {
        services.fill()
        openLast()
        start()
        tap("Lentil soup.md")
        waitUntil { current().lastNote == Samples.SOUP }
        scenario.recreate()
        show()
        field { }
        tapIcon(R.string.back)
        waitFor("Book list.md")
    }

    @Test
    fun `a shared text goes before the last note`() {
        services.fill()
        runBlocking { settings.update { it.copy(openLast = true, lastNote = Samples.SOUP) } }
        shadowOf(Looper.getMainLooper()).idle()
        Editors.of(services).receive("Shared", "from the browser")
        start()
        waitUntil { isEditorShown() }
        field { assertEquals("from the browser", it.text.toString()) }
        tapIcon(R.string.back)
        waitFor("Book list.md")
        waitUntil { !isEditorShown() }
    }

    @Test
    fun `the last note is opened after the unlock`() {
        services.fill()
        runBlocking { settings.update { it.copy(openLast = true, lastNote = Samples.SOUP, appLock = true) } }
        start()
        waitUntil { isShown(text(R.string.unlock)) && screenLock.questions.isNotEmpty() }
        assertFalse(isEditorShown())
        scenario.onActivity { lock.answered(true) }
        waitUntil { isEditorShown() }
        field { assertEquals(Samples.SOUP_TEXT, it.text.toString()) }
    }

    @Test
    fun `a new note is remembered as soon as it exists, but not after Back`() {
        openLast()
        start()
        tapIcon(R.string.new_note)
        field { it.append("Milk") }
        pause(1_100)
        waitUntil { current().lastNote != null }
        tapIcon(R.string.back)
        tap(R.string.save)
        waitUntil { current().lastNote == null }
        tapIcon(R.string.new_note)
        field { it.append("Bread") }
        // The first save ends while the editor is still moving away.
        compose.mainClock.autoAdvance = false
        compose.onNode(hasContentDescription(text(R.string.back))).performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNode(hasText(text(R.string.save))).performClick()
        compose.mainClock.advanceTimeBy(100)
        val end = System.nanoTime() + 5_000_000_000
        while (texts().size < 2 && System.nanoTime() < end) shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, texts().size)
        // Without waiting for idle, which would end the animation.
        repeat(5) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        compose.mainClock.advanceTimeBy(50)
        assertTrue(isEditorShown())
        compose.mainClock.autoAdvance = true
        pause(1_000)
        assertNull(current().lastNote)
    }

    @Test
    fun `a last note that is in the trash is not opened`() {
        services.fill()
        openLast()
        start()
        tap("Lentil soup.md")
        waitUntil { current().lastNote == Samples.SOUP }
        scenario.close()
        services.notes.delete(Samples.SOUP)
        start()
        waitFor("Book list.md")
        assertFalse(isEditorShown())
        waitUntil { current().lastNote == null }
    }

    @Test
    fun `without the setting the app starts with the list and remembers nothing`() {
        services.fill()
        start()
        tap("Lentil soup.md")
        field { }
        assertNull(current().lastNote)
        startAgain()
        waitFor("Book list.md")
        assertFalse(isEditorShown())
    }

    // --- settings ------------------------------------------------------------------------------------------------

    private fun settingsScreen() {
        tapIcon(R.string.more_options)
        tap(R.string.settings)
    }

    @Test
    fun `the end of the settings has the version, the source and the language`() {
        start()
        settingsScreen()
        node(text(R.string.source_code)).performScrollTo()
        val context = RuntimeEnvironment.getApplication()
        val version = checkNotNull(context.packageManager.getPackageInfo(context.packageName, 0).versionName)
        assertTrue(isShown(text(R.string.version, version)))
        tap(R.string.source_code)
        val app = shadowOf(RuntimeEnvironment.getApplication())
        assertEquals(Uri.parse("https://github.com/artemiuss/notes-android"), app.nextStartedActivity.data)
        node(text(R.string.language)).performScrollTo().performClick()
        compose.waitForIdle()
        val language = app.nextStartedActivity
        assertEquals("android.settings.APP_LOCALE_SETTINGS", language.action)
        assertEquals("package:${RuntimeEnvironment.getApplication().packageName}", language.dataString)
    }

    @Test
    @Config(sdk = [28])
    fun `an old Android has no language setting for an app`() {
        start()
        settingsScreen()
        node(text(R.string.source_code)).performScrollTo()
        assertFalse(isShown(text(R.string.language)))
        node(text(R.string.open_last)).performScrollTo().performClick()
        waitUntil { current().openLast }
    }
}
