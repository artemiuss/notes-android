package io.github.artemiuss.notes.ui

import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.delete
import io.github.artemiuss.notes.sync.textHash
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.note
import io.github.artemiuss.notes.ui.Samples.saved
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CompareScreenTest : AppTest() {
    private val copyName = "Plan (conflict, Pixel 8, 2026-12-29 14-03).md"

    private fun menu(@StringRes item: Int) {
        tapIcon(R.string.more_options)
        tap(item)
    }

    /** What a screen reader says about the changed lines on the screen, from top to bottom. */
    private fun changes(): List<String> {
        val beginnings = listOf(R.string.compare_removed_line, R.string.compare_added_line).map { text(it, "") }
        return compose.onAllNodes(SemanticsMatcher("any") { true }).fetchSemanticsNodes()
            .sortedBy { it.positionInRoot.y }
            .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() }
            .filter { spoken -> beginnings.any { spoken.startsWith(it) } }
    }

    private fun removed(line: String) = text(R.string.compare_removed_line, line)
    private fun added(line: String) = text(R.string.compare_added_line, line)
    private fun waitForChanges(vararg lines: String) = waitUntil { changes() == lines.toList() }

    private fun pair(first: String, second: String, mark: Mark? = null) {
        services.note("a", "Plan.md", first, "2026-12-29T10:00:00Z", mark?.let { Mark.CONFLICT_DRIVE })
        services.note("b", copyName, second, "2026-12-29T14:03:00Z", mark)
    }

    private fun put(id: String, name: String, bytes: ByteArray) {
        val hash = textHash(bytes)
        services.storage.texts[hash] = bytes
        services.storage.transaction { put(Note(id, name, hash, Samples.NOW)) }
    }

    /** Opens the comparison from the original note. */
    private fun compare() {
        start()
        tap("Plan.md")
        menu(R.string.compare_with_other)
    }

    /** The first button belongs to the first version, which is the original. */
    private fun keep(index: Int): SemanticsNodeInteraction {
        waitFor(text(R.string.compare_keep))
        return compose.onAllNodes(hasText(text(R.string.compare_keep)))[index]
    }

    // --- the way there -------------------------------------------------------------------------------------------

    @Test
    fun `both banners lead to the comparison, which says which version is which`() {
        pair("Milk\nBread", "Milk\nTea", Mark.CONFLICT_PHONE)
        start()
        for (name in listOf("Plan.md", copyName)) {
            tap(name)
            tap(R.string.compare)
            waitForChanges(removed("Bread"), added("Tea"))
            val drive = compose.onNodeWithText(text(R.string.compare_from_drive)).fetchSemanticsNode().positionInRoot.y
            val phone = compose.onNodeWithText(text(R.string.compare_from_phone)).fetchSemanticsNode().positionInRoot.y
            assertTrue(drive < phone, "removed lines are from the first version")
            tapIcon(R.string.back)
            tapIcon(R.string.back)
        }
    }

    @Test
    fun `an edit that went on in a copy can be compared at once`() {
        services.note("a", "Plan.md", "Milk", "2026-12-29T10:00:00Z")
        start()
        tap("Plan.md")
        field { it.append(" and tea") }
        services.note("a", "Plan.md", "Milk and bread", "2026-12-29T11:00:00Z")
        pause(1_100)
        waitFor(text(R.string.notice_conflict_copy))
        tap(R.string.compare)
        waitForChanges(removed("Milk and bread"), added("Milk and tea"))
        // The editor that comes back must not go on saying that there are two versions.
        compose.onAllNodes(hasText(text(R.string.compare_keep)))[1].performClick()
        tap(R.string.compare_move_to_trash)
        waitUntil { texts().values.toList() == listOf("Milk and tea") && !isShown(text(R.string.compare_keep)) }
        assertEquals("Milk and tea", field { it.text.toString() })
        waitUntil { !isShown(text(R.string.notice_conflict_copy)) }
    }

    @Test
    fun `after the marks are gone, the menu still finds the other version`() {
        pair("Milk", "Tea", Mark.CONFLICT_PHONE)
        services.note("other", "Other.md", "nothing", "2026-12-29T10:00:00Z")
        start()
        tap("Other.md")
        tapIcon(R.string.more_options)
        node(text(R.string.compare_with_other)).assertIsNotEnabled()
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }   // leaves the note together with the menu
        for (name in listOf(copyName, "Plan.md")) {
            tap(name)
            tap(R.string.got_it)
            waitUntil { !isShown(text(R.string.got_it)) }
            assertFalse(isShown(text(R.string.compare)))
            if (name == copyName) tapIcon(R.string.back)
        }
        menu(R.string.compare_with_other)
        waitForChanges(removed("Milk"), added("Tea"))
        // Nothing says any more that it was this phone, so the name does.
        assertTrue(isShown(text(R.string.compare_from_device, "Pixel 8")))
        assertTrue(isShown(text(R.string.compare_original)))
    }

    @Test
    fun `without another version, the banner has no such button`() {
        services.note("b", copyName, "Tea", "2026-12-29T14:03:00Z", Mark.CONFLICT_PHONE)
        start()
        tap(copyName)
        waitFor(text(R.string.got_it))
        assertFalse(isShown(text(R.string.compare)))
    }

    @Test
    fun `with several copies the user chooses`() {
        pair("Milk", "Tea", Mark.CONFLICT_PHONE)
        services.note("c", "Plan (conflict, Tablet, 2026-12-28 10-00).md", "Coffee", "2026-12-28T10:00:00Z")
        start()
        tap("Plan.md")
        tap(R.string.compare)
        waitFor(text(R.string.compare_choose, "Plan.md"))
        assertTrue(isShown(text(R.string.compare_from_phone)))
        compose.onNode(hasText("Tablet, 2026", substring = true)).performClick()
        waitForChanges(removed("Milk"), added("Coffee"))
        assertTrue(isShown(text(R.string.compare_from_device, "Tablet")))
        tapIcon(R.string.back)
        services.notes.delete("b")
        waitUntil { !isShown("Pixel 8") }
        services.notes.delete("c")
        waitFor(text(R.string.compare_nothing))
    }

    // --- the comparison ------------------------------------------------------------------------------------------

    @Test
    fun `unchanged parts are folded, and what is unfolded stays so after a rotation`() {
        val lines = List(30) { "line $it" }
        pair(lines.joinToString("\n"), (lines.take(15) + "new" + lines.drop(15)).joinToString("\n"))
        compare()
        waitForChanges(added("new"))
        val hidden = resources.getQuantityString(R.plurals.compare_unchanged, 12, 12)
        assertEquals(2, compose.onAllNodes(hasText(hidden)).fetchSemanticsNodes().size)
        assertTrue(isShown("line 12"))
        assertFalse(isShown("line 11"))
        compose.onAllNodes(hasText(hidden))[0].performClick()
        waitUntil { isShown("line 11") }
        assertTrue(isShown("line 0"))
        assertFalse(isShown("line 29"))
        scenario.recreate()
        show()
        services.notes.rename("a", "Lines.md")   // the texts are the same, so this must not fold anything
        waitFor("Lines.md")
        assertTrue(isShown("line 11"))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(hidden))
        assertFalse(isShown("line 29"))
    }

    @Test
    fun `an empty line and one without a partner are spoken, too`() {
        pair("Milk", "Milk\n\nTea")
        compare()
        waitForChanges(added(text(R.string.compare_empty_line)), added("Tea"))
        val none = resources.getQuantityString(R.plurals.compare_only_here, 0, 0)
        val two = resources.getQuantityString(R.plurals.compare_only_here, 2, 2)
        assertTrue(isShown(none) && isShown(two))
    }

    @Test
    fun `line breaks are no difference, but the screen says so`() {
        pair("a\nb", "a\r\nb")
        compare()
        waitFor(text(R.string.compare_same_line_breaks))
        assertEquals(emptyList(), changes())
    }

    @Test
    fun `an invisible mark, equal files and files that only look equal are told apart`() {
        pair("a", "a")
        compare()
        waitFor(text(R.string.compare_same))
        put("b", copyName, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 'a'.code.toByte()))
        waitFor(text(R.string.compare_same_mark))
        put("a", "Plan.md", "\uFEFFa".toByteArray(Charsets.UTF_16LE))
        put("b", copyName, "\uFEFFa".toByteArray(Charsets.UTF_16BE))
        waitFor(text(R.string.compare_same_unreadable))
        assertEquals(2, compose.onAllNodes(hasText(text(R.string.compare_not_utf8))).fetchSemanticsNodes().size)
    }

    @Test
    fun `a file that is not UTF-8 is compared as far as it can be read`() {
        pair("a", "a\nTea")
        put("a", "Plan.md", "Milk\n".encodeToByteArray() + 0xE4.toByte())
        compare()
        waitForChanges(removed("Milk"), removed("ä"), added("a"), added("Tea"))
        assertTrue(isShown(text(R.string.compare_not_utf8)))
    }

    @Test
    fun `a damaged text is not compared until it is repaired`() {
        pair("Milk", "Tea")
        val hash = services.notes.list().single { it.id == "a" }.text
        val good = assertNotNull(services.storage.texts.put(hash, "wrong".encodeToByteArray()))
        start()
        tap(copyName)
        menu(R.string.compare_with_other)
        waitFor(text(R.string.compare_damaged, "Plan.md"))
        assertFalse(isShown(text(R.string.compare_keep)))
        services.storage.texts[hash] = good
        services.sync.status.value = services.sync.status.value.copy(lastRunAt = Samples.NOW)
        waitForChanges(removed("Milk"), added("Tea"))
    }

    // --- changes while it is open --------------------------------------------------------------------------------

    @Test
    fun `a note that goes, comes back or gets another name while the screen is open`() {
        pair("Milk", "Tea")
        compare()
        waitForChanges(removed("Milk"), added("Tea"))
        services.notes.rename("a", "Shopping.md")
        waitFor("Shopping.md")
        waitForChanges(removed("Milk"), added("Tea"))
        services.notes.delete("a")
        waitFor(text(R.string.compare_gone, "Shopping.md"))
        assertFalse(isShown(text(R.string.compare_keep)))
        assertTrue(isShown(text(R.string.compare_open, copyName)))
        services.notes.restore(services.notes.saved().single().id)
        waitForChanges(removed("Milk"), added("Tea"))
        services.notes.delete("b")
        waitFor(text(R.string.compare_gone, copyName))
        tap(text(R.string.compare_open, "Shopping.md"))
        assertEquals("Milk", field { it.text.toString() })
    }

    @Test
    fun `a new text is compared again and closes the question about the old one`() {
        pair("Milk", "Tea")
        compare()
        keep(0).performClick()
        waitFor(text(R.string.compare_keep_title))
        services.note("b", copyName, "Tea and coffee", "2026-12-29T14:10:00Z")
        waitForChanges(removed("Milk"), added("Tea and coffee"))
        waitUntil { !isShown(text(R.string.compare_keep_title)) }
        assertEquals(2, texts().size)
    }

    // --- keeping one version -------------------------------------------------------------------------------------

    @Test
    fun `keeping the version from the phone moves the original to the trash, and it can be brought back`() {
        pair("Milk", "Tea", Mark.CONFLICT_PHONE)
        services.connected()
        compare()
        keep(1).performClick()
        waitFor(text(R.string.compare_keep_text, "Plan.md", copyName))
        tap(R.string.cancel)
        assertEquals(2, texts().size)
        keep(1).performClick()
        tap(R.string.compare_move_to_trash)
        waitUntil { texts() == mapOf(copyName to "Tea") }
        assertEquals("Milk", services.notes.bytes(services.notes.saved().single().text).decodeToString())
        // The editor below was the one of the note that is gone.
        waitUntil { isShown(copyName) && !isShown(text(R.string.compare_keep)) }
        assertEquals("Tea", field { it.text.toString() })
        waitUntil { services.notes.list().single().mark == null }
        tap(R.string.undo)
        waitUntil { texts() == mapOf("Plan.md" to "Milk", copyName to "Tea") }
        tapIcon(R.string.back)
        waitFor(text(R.string.date))
    }

    @Test
    fun `keeping the version from Drive moves the copy to the trash`() {
        pair("Milk", "Tea")
        compare()
        keep(0).performClick()
        waitFor(text(R.string.compare_keep_text, copyName, "Plan.md"))
        tap(R.string.compare_move_to_trash)
        waitUntil { texts() == mapOf("Plan.md" to "Milk") }
        waitUntil { !isShown(text(R.string.compare_from_device, "Pixel 8")) }
        assertEquals("Milk", field { it.text.toString() })
    }

    @Test
    fun `a text that is not saved yet is compared, and until then nothing can be removed`() {
        pair("Milk", "Tea")
        start()
        tap("Plan.md")
        services.storage.diskFull = true
        field { it.append(" and bread") }
        menu(R.string.compare_with_other)
        waitForChanges(removed("Milk and bread"), added("Tea"))
        assertTrue(isShown(text(R.string.compare_unsaved)))
        keep(0).assertIsNotEnabled()
        keep(1).assertIsNotEnabled()
        assertEquals("Milk", texts()["Plan.md"])
        services.storage.diskFull = false
        pause(3_000)   // the editor tries again by itself
        waitUntil { texts()["Plan.md"] == "Milk and bread" && !isShown(text(R.string.compare_unsaved)) }
        keep(0).assertIsEnabled()
        waitForChanges(removed("Milk and bread"), added("Tea"))
    }

    @Test
    fun `what is typed in an editor opened from the comparison is in it afterwards`() {
        pair("Milk", "Tea")
        compare()
        waitForChanges(removed("Milk"), added("Tea"))
        services.storage.diskFull = true
        compose.onAllNodes(hasText(text(R.string.open)))[1].performClick()
        field { it.append(" with lemon") }
        tapIcon(R.string.back)
        tap(R.string.save)
        waitForChanges(removed("Milk"), added("Tea with lemon"))
        keep(0).assertIsNotEnabled()
        services.storage.diskFull = false
        pause(3_000)
        waitUntil { texts()[copyName] == "Tea with lemon" }
        waitUntil { !isShown(text(R.string.compare_unsaved)) }
    }

    @Test
    fun `nothing is moved if one of the texts is not the one that was shown`() {
        pair("Milk", "Tea")
        start()
        val messages = mutableListOf<Int>()
        val notes = services.notes.list().associateBy { it.id }
        fun version(id: String, hash: String?) = Version(notes.getValue(id), null, "", hash, notUtf8 = false)
        scenario.onActivity {
            val model = AppModel(services, settings)
            services.appScope.launch { model.messages.collect { messages += it.text } }
            val compare = CompareViewModel(model, CompareRoute("a", "b"))
            val (a, b) = notes.getValue("a").text to notes.getValue("b").text
            for ((kept, removed) in listOf("old" to b, a to "old", null to b, a to null)) {
                compare.keep(version("a", kept), version("b", removed)) { error("must not happen") }
            }
        }
        waitUntil { messages.size == 4 }
        assertEquals(setOf(R.string.compare_changed), messages.toSet())
        assertEquals(2, texts().size)
    }

    // --- a previous version --------------------------------------------------------------------------------------

    @Test
    fun `a previous version is compared with the current text, also with one that is not saved`() {
        services.fill()
        start()
        tap("Lentil soup.md")
        services.storage.diskFull = true
        field { it.setText("Serves 3, about 40 minutes.") }
        menu(R.string.previous_versions)
        tap(R.string.reason_previous_version)
        tap(R.string.compare_with_current)
        waitForChanges(removed("Serves 2, about 40 minutes."), added("Serves 3, about 40 minutes."))
        assertTrue(isShown(text(R.string.compare_previous)) && isShown(text(R.string.compare_current)))
        assertFalse(isShown(text(R.string.compare_keep)))
        services.storage.transaction { removeSaved("v1") }
        waitFor(text(R.string.saved_missing))
        services.storage.diskFull = false
    }

    @Test
    fun `a text whose note is gone cannot be compared`() {
        services.saved("s", Saved.Kind.DELETED_ON_PHONE, "Menu.md", "Soup", 1)
        start()
        menu(R.string.trash)
        tap("Menu.md")
        waitFor("Soup")
        assertFalse(isShown(text(R.string.compare_with_current)))
    }

    @Test
    fun `tabs and very long lines are shown`() {
        runBlocking { settings.update { it.copy(wrapLines = false, lineNumbers = false) } }
        val long = "word ".repeat(1_500)
        pair("a\t1\n$long", "a\t2\n$long")
        compare()
        waitForChanges(removed("a\t1"), added("a\t2"))
        tap(resources.getQuantityString(R.plurals.compare_unchanged, 1, 1))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("word word", substring = true))
    }
}
