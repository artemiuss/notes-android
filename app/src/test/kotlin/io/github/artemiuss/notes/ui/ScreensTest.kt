package io.github.artemiuss.notes.ui
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.EditText
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import com.google.android.gms.common.api.CommonStatusCodes
import io.github.artemiuss.notes.ConnectionState
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.google.GoogleException
import io.github.artemiuss.notes.google.OtherAccountException
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.FolderChange
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.note
import io.github.artemiuss.notes.ui.Samples.removals
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ScreensTest : AppTest() {
    private fun menu(item: Int) {
        tapIcon(R.string.more_options)
        tap(item)
    }

    /** The order of the names on the screen. */
    private fun names(): List<String> {
        val names = services.notes.list().map { it.name }
        return compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
            .filter { node -> node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text in names } }
            .sortedBy { it.positionInRoot.y }
            .map { it.config[SemanticsProperties.Text].first().text }
    }

    // --- list ----------------------------------------------------------------------------------------------------

    @Test
    fun `without an account the app works and offers to connect`() {
        start()
        waitFor(text(R.string.banner_not_connected))
        tapIcon(R.string.new_note)
        field { it.append("Milk") }
        pause(1_100)
        waitUntil { texts().values.toList() == listOf("Milk") }
        tapIcon(R.string.back)
        tap(R.string.save)
        waitFor("Milk")
        waitUntil { compose.onAllNodes(hasContentDescription(text(R.string.state_only_on_phone)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        tap(R.string.connect)
        waitFor(text(R.string.sign_in_explanation))
    }

    @Test
    fun `a database that cannot be read is reported`() {
        services.unreadable = true
        start()
        waitFor(text(R.string.database_unreadable))
    }

    @Test
    fun `a database that breaks while a note is open does not close the editor`() {
        services.note("1", "A.md", "one", "2026-12-01T00:00:00Z")
        start()
        tap("A.md")
        field { it.append(" two") }
        services.unreadable = true
        services.note("2", "B.md", "new", "2026-12-02T00:00:00Z")
        pause(1_100)
        waitUntil { texts()["A.md"] == "one two" }
        assertTrue(isShown("A.md"))
    }

    @Test
    fun `notes are sorted by date or name in both directions`() {
        services.note("1", "б.md", "", "2026-12-01T00:00:00Z")
        services.note("2", "А.md", "", "2026-12-03T00:00:00Z")
        services.note("3", "в.md", "", "2026-12-02T00:00:00Z")
        start()
        waitFor("б.md")
        assertEquals(listOf("А.md", "в.md", "б.md"), names())
        fun sort(old: Int, new: Int) {
            tapIcon(text(R.string.sorted, text(old)))
            tap(new)
        }
        sort(R.string.sort_newest, R.string.sort_oldest)
        waitUntil { names() == listOf("б.md", "в.md", "А.md") }
        sort(R.string.sort_oldest, R.string.sort_a_z)
        waitUntil { names() == listOf("А.md", "б.md", "в.md") }
        sort(R.string.sort_a_z, R.string.sort_z_a)
        waitUntil { names() == listOf("в.md", "б.md", "А.md") }
    }

    @Test
    fun `search ignores case in names and texts, also in Russian`() {
        services.fill()
        start()
        tapIcon(R.string.search)
        fun search(query: String) = compose.onNode(hasSetTextAction()).performTextReplacement(query)
        search("фАСОЛЬ")
        waitUntil { names() == listOf("План огорода.md") }
        search("план ОГ")
        waitUntil { names() == listOf("План огорода.md") }
        search("PASSPORT")
        waitUntil { names() == listOf(Samples.COPY_NAME, "Packing list.md") }
        search("nowhere")
        waitFor(text(R.string.nothing_found, "nowhere"))
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitUntil { names().size == 7 }
    }

    @Test
    fun `a damaged text is shown as damaged until it is repaired`() {
        services.fill()
        services.connected()
        val hash = services.notes.list().single { it.id == "garden" }.text
        val good = assertNotNull(services.storage.texts.put(hash, "wrong".encodeToByteArray()))
        start()
        waitFor(text(R.string.state_damaged))
        services.storage.texts[hash] = good
        services.sync.status.value = services.sync.status.value.copy(lastRunAt = Samples.NOW)
        waitFor("Помидоры")
        assertFalse(isShown(text(R.string.state_damaged)))
    }

    private fun spins() =
        compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isNotEmpty()

    private fun pull() {
        compose.onAllNodes(hasScrollToIndexAction())[0].performTouchInput { swipeDown(startY = top + 10, endY = bottom - 10) }
    }

    private fun status(running: Boolean, at: Long?, result: SyncResult = SyncResult.Finished(0)) {
        services.sync.status.value = SyncStatus(running, at, at, result)
    }

    private fun pullUntil(result: SyncResult) {
        services.fill()
        services.connected()
        services.sync.onStart = { status(running = true, services.sync.status.value.lastRunAt) }
        start()
        waitFor("Serves 4")
        pull()
        waitUntil { spins() }
        pause(20_000)
        assertTrue(spins(), "the run has not ended")
        assertEquals(1, services.sync.started)
        status(running = false, Samples.NOW, result)
        waitUntil { !spins() }
        assertEquals(1, services.sync.started)
    }

    @Test
    fun `a pull starts one sync, and the indicator goes after success`() = pullUntil(SyncResult.Finished(0))

    @Test
    fun `the indicator goes after an error`() = pullUntil(SyncResult.Stopped(SyncResult.Reason.DRIVE_ERROR))

    @Test
    fun `the indicator goes after a run that was too short to be seen or never started`() {
        services.note("short", "Short.md", "one note, much shorter than the screen", "2026-12-29T10:00:00Z")
        services.connected()
        start()
        waitFor("one note")
        services.sync.onStart = { status(running = false, Samples.NOW) }
        pull()
        waitUntil { services.sync.started == 1 }
        waitUntil { !spins() }
        services.sync.onStart = {}
        pull()
        waitUntil { services.sync.started == 2 }
        waitUntil { !spins() }
    }

    @Test
    fun `a pull works in an empty list and on the sync screen`() {
        services.connected()
        start()
        waitFor(text(R.string.no_notes))
        pull()
        waitUntil { services.sync.started == 1 }
        tapIcon(R.string.sync)
        waitFor(text(R.string.no_activity))
        pull()
        waitUntil { services.sync.started == 2 }
    }

    @Test
    fun `without a folder a pull offers to connect and shows no indicator`() {
        services.fill()
        start()
        waitFor("Serves 4")
        pull()
        waitFor(text(R.string.message_connect_first))
        assertFalse(spins())
        assertEquals(0, services.sync.started)
        tap(R.string.connect_short)
        waitFor(text(R.string.sign_in_explanation))
    }

    @Test
    fun `a run that nobody pulled for only shows the text`() {
        services.fill()
        services.connected()
        status(running = true, null)
        start()
        waitFor(text(R.string.syncing))
        assertFalse(spins())
    }

    @Test
    fun `a note can be deleted from the list and brought back`() {
        services.fill()
        start()
        node("Book list.md").performTouchInput { longClick() }
        tap(R.string.delete)
        waitUntil { "Book list.md" !in texts() }
        tap(R.string.undo)
        waitUntil { "Book list.md" in texts() }
    }

    @Test
    fun `a turned switch says its new state in words`() {
        start()
        menu(R.string.settings)
        for (row in listOf(R.string.line_numbers, R.string.open_last)) {
            val switch = node(text(row)).performScrollTo()
            fun words() = switch.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
            val before = words()
            val after = mapOf("On" to "Off", "Off" to "On")[before] ?: error("The state is $before")
            for (expected in listOf(after, before)) {
                switch.performClick()
                waitUntil { words() == expected }
            }
        }
    }

    @Test
    fun `a compact list is denser, but every state can still be read and every note can be tapped`() {
        services.fill()
        services.connected()
        start()
        waitFor("Помидоры")
        fun rows() = compose.onAllNodes(hasClickAction() and hasText(".md", substring = true)).fetchSemanticsNodes()
        fun height() = rows().sumOf { it.size.height }
        val comfortable = height()
        menu(R.string.settings)
        node(text(R.string.density_compact)).performScrollTo().performClick()
        // Independent of the previews: first with them, then without.
        tapIcon(R.string.back)
        waitUntil { rows().isNotEmpty() && height() < comfortable * 0.75 }
        waitFor("Помидоры")
        waitFor(text(R.string.state_conflict_phone))
        waitFor(text(R.string.state_not_in_drive))
        assertFalse(isShown(text(R.string.state_synced)))
        val synced = hasContentDescription(text(R.string.state_synced))
        assertEquals(4, compose.onAllNodes(synced, useUnmergedTree = true).fetchSemanticsNodes().size)

        menu(R.string.settings)
        node(text(R.string.show_previews)).performScrollTo().performClick()
        tapIcon(R.string.back)
        waitUntil { rows().isNotEmpty() && !isShown("Помидоры") }
        val density = resources.displayMetrics.density
        assertTrue(rows().all { it.size.height >= 48 * density - 1 })
    }

    // --- editor --------------------------------------------------------------------------------------------------

    @Test
    fun `leaving the editor saves`() {
        services.fill()
        start()
        tap("Lentil soup.md")
        field {
            assertEquals(Samples.SOUP_TEXT, it.text.toString())
            it.append("\nMore")
        }
        tapIcon(R.string.back)
        tap(R.string.save)
        waitUntil { texts()["Lentil soup.md"] == Samples.SOUP_TEXT + "\nMore" }
    }

    @Test
    fun `stopping the app saves`() {
        services.fill()
        start()
        tap("Lentil soup.md")
        field { it.append("!") }
        scenario.moveToState(Lifecycle.State.CREATED)
        waitUntil { texts()["Lentil soup.md"] == Samples.SOUP_TEXT + "!" }
    }

    @Test
    fun `rotation keeps unsaved text and the cursor`() {
        services.fill()
        services.storage.diskFull = true
        start()
        tap("Lentil soup.md")
        field {
            it.append("!")
            it.setSelection(3)
        }
        scenario.recreate()
        show()
        field {
            assertEquals(Samples.SOUP_TEXT + "!", it.text.toString())
            assertEquals(3, it.selectionStart)
        }
        services.storage.diskFull = false
        tap(R.string.try_again)
        waitUntil { texts()["Lentil soup.md"] == Samples.SOUP_TEXT + "!" }
    }

    @Test
    fun `pasted CRLF becomes LF and stays one line ending in a CRLF file`() {
        services.note("crlf", "Windows.md", "a\r\nb", "2026-12-29T10:00:00Z")
        start()
        tap("Windows.md")
        field {
            assertEquals("a\nb", it.text.toString())
            it.append("\r\nc")
            assertEquals("a\nb\nc", it.text.toString())
        }
        pause(1_100)
        waitUntil { texts()["Windows.md"] == "a\r\nb\r\nc" }
    }

    @Test
    fun `a text from sync appears in the open editor and undo does not bring the old one back`() {
        services.fill()
        start()
        tap("Lentil soup.md")
        field { it.append("!") }
        pause(1_100)
        waitUntil { texts()["Lentil soup.md"] == Samples.SOUP_TEXT + "!" }
        services.note(Samples.SOUP, "Lentil soup.md", "From the computer", "2026-12-29T14:19:00Z")
        waitUntil { field { it.text.toString() } == "From the computer" }
        field { it.onTextContextMenuItem(android.R.id.undo) }
        compose.waitForIdle()
        assertEquals("From the computer", field { it.text.toString() })
        assertEquals("From the computer", texts()["Lentil soup.md"])
    }

    @Test
    fun `rename and delete in the editor`() {
        services.fill()
        start()
        tap("Lentil soup.md")
        menu(R.string.rename)
        compose.onNode(hasSetTextAction()).performTextReplacement("Soup")
        compose.onNode(hasText(text(R.string.rename)) and hasClickAction()).performClick()
        waitUntil { "Soup.md" in texts() }
        waitFor("Soup.md")
        menu(R.string.delete)
        waitFor(text(R.string.message_deleted))
        assertFalse("Soup.md" in texts())
        tap(R.string.undo)
        waitUntil { "Soup.md" in texts() }
    }

    @Test
    fun `the conflict mark is cleared by the button, not by opening the note`() {
        services.fill()
        start()
        tap(Samples.COPY_NAME)
        waitFor(text(R.string.mark_conflict_phone))
        assertEquals(Mark.CONFLICT_PHONE, services.notes.list().single { it.id == Samples.COPY }.mark)
        tap(R.string.got_it)
        waitUntil { services.notes.list().single { it.id == Samples.COPY }.mark == null }
        waitUntil { !isShown(text(R.string.mark_conflict_phone)) }
    }

    @Test
    fun `a file that is not UTF-8 is read-only`() {
        services.notes.create("Old.txt", "привет".toByteArray(charset("windows-1251")))
        start()
        tap("Old.txt")
        waitFor(text(R.string.read_only_not_utf8))
        scenario.onActivity { assertEquals(null, it.findViewById(R.id.note_text)) }
    }

    @Test
    fun `the text has the focus, selection and place again after the activity is recreated`() {
        services.note("long", "Long.md", List(300) { "line $it" }.joinToString("\n"), "2026-12-29T10:00:00Z")
        start()
        tap("Long.md")
        field { }
        pause(100)   // before it is drawn for the first time, it goes to the place from the last time
        fun scroll(it: EditText) = it.parent as NoteEditText
        field {
            it.requestFocus()
            it.setSelection(1_000, 1_010)
            it.bringPointIntoView(1_010)   // on a phone, the next drawing does this
        }
        waitUntil { field { scroll(it).scrollY } > 0 }
        pause(500)
        val place = field { scroll(it).scrollY }
        repeat(2) {
            scenario.recreate()
            show()
            pause(100)
            field {
                assertTrue(it.isFocused)
                assertEquals(1_000 to 1_010, it.selectionStart to it.selectionEnd)
                assertEquals(place.toFloat(), scroll(it).scrollY.toFloat(), it.lineHeight.toFloat())
            }
        }
    }

    @Test
    fun `a text without the focus does not get it when the activity is recreated`() {
        services.note("long", "Long.md", List(300) { "line $it" }.joinToString("\n"), "2026-12-29T10:00:00Z")
        start()
        tap("Long.md")
        field { (it.parent as NoteEditText).scrollTo(0, 5 * it.lineHeight) }
        scenario.recreate()
        show()
        pause(100)
        field {
            assertFalse(it.isFocused)
            assertEquals(5f * it.lineHeight, (it.parent as NoteEditText).scrollY.toFloat(), 2f * it.lineHeight)
        }
    }

    @Test
    fun `long lines can be shown without wrapping, and switching changes nothing else`() {
        val table = "name\tprice\n" + "a long line ".repeat(40) + "\nend"
        services.note("table", "Table.md", table, "2026-12-29T10:00:00Z")
        start()
        tap("Table.md")
        val wrapped = field {
            it.setSelection(7)
            it.lineCount
        }
        assertTrue(wrapped > 3)
        val puts = services.storage.puts
        menu(R.string.wrap_lines)
        waitUntil { field { it.lineCount } == 3 }
        field {
            assertEquals(7, it.selectionStart)
            assertEquals(table, it.text.toString())
            assertEquals(0, it.scrollX)
        }
        pause(6_000)
        assertEquals(puts, services.storage.puts)
        assertFalse(isShown(text(R.string.editor_saving)))

        // Typing at the end of the long line: the text moves sideways to keep the cursor visible.
        field {
            it.requestFocus()
            it.setSelection(table.length - 4)
            it.text.insert(it.selectionEnd, "!")
        }
        field {
            val cursor = it.layout.getPrimaryHorizontal(it.selectionEnd) - it.scrollX
            assertTrue(it.scrollX > 0 && cursor in 0f..it.width.toFloat(), "cursor at $cursor, scrolled ${it.scrollX}")
        }
        menu(R.string.wrap_lines)
        waitUntil { field { it.lineCount } == wrapped }
        assertEquals(0, field { it.scrollX })
    }

    @Test
    fun `a text without wrapping is dragged sideways and up and down`() {
        val lines = List(200) { "line $it " + "x".repeat(200) }.joinToString("\n")
        services.note("table", "Table.md", lines, "2026-12-29T10:00:00Z")
        runBlocking { settings.update { it.copy(wrapLines = false) } }
        start()
        tap("Table.md")
        fun drag(dx: Float, dy: Float) {
            field { }
            scenario.onActivity { activity ->
                val editor = activity.findViewById<EditText>(R.id.note_text).parent as NoteEditText
                val start = SystemClock.uptimeMillis()
                fun send(action: Int, part: Float) = MotionEvent.obtain(
                    start, start + (part * 400).toLong(), action, 700f + dx * part, 900f + dy * part, 0,
                ).also { editor.dispatchTouchEvent(it) }.recycle()
                send(MotionEvent.ACTION_DOWN, 0f)
                for (i in 1..10) send(MotionEvent.ACTION_MOVE, i / 10f)
                send(MotionEvent.ACTION_CANCEL, 1f)
            }
        }
        fun position() = field { it.scrollX to (it.parent as NoteEditText).scrollY }
        drag(-500f, 20f)
        assertTrue(position().first in 300..500 && position().second == 0, "${position()}")
        drag(20f, -500f)
        assertTrue(position().first in 300..500 && position().second in 300..500, "${position()}")
        repeat(30) { drag(-600f, 0f) }
        field {
            val right = it.scrollX + it.width - it.totalPaddingLeft - it.totalPaddingRight
            assertEquals(it.layout.getLineRight(20), right.toFloat(), 1f, "not beyond the end")
        }
        repeat(30) { drag(600f, 0f) }
        assertEquals(0, position().first)
    }

    @Test
    fun `columns line up in both monospaced typefaces, also in Cyrillic`() {
        services.note("table", "Table.md", "ab\tx\nщцґїіє\tx\niiiiiii\tx\n1234567 x\n->!=\tx", "2026-12-29T10:00:00Z")
        for (typeface in listOf(NoteTypeface.MONOSPACE, NoteTypeface.JETBRAINS_MONO)) {
            runBlocking { settings.update { it.copy(typeface = typeface) } }
            if (typeface == NoteTypeface.MONOSPACE) start().also { tap("Table.md") }
            val expected = typeface.load(RuntimeEnvironment.getApplication())
            waitUntil { field { it.typeface == expected } }
            field { field ->
                val columns = field.text.indices.filter { field.text[it] == 'x' }.map { field.layout.getPrimaryHorizontal(it) }
                assertEquals(5, columns.size)
                assertTrue(columns.max() - columns.min() <= 1f, "$typeface: $columns")
                val widths = "щцґїієiW->".map { field.paint.measureText(it.toString()) }
                assertEquals(1, widths.toSet().size, "$typeface: $widths")
                assertEquals(2 * widths[0], field.paint.measureText("->"))
                // The read-only views calculate the same stops.
                val (_, tabs) = withTabs(field.text.toString(), field.paint, Density(field.resources.displayMetrics.density))
                assertEquals(setOf(6, 2, 1, 4), tabs.keys.mapTo(HashSet()) { (it.toFloat() / widths[0]).roundToInt() })
            }
        }
    }

    // --- sync ----------------------------------------------------------------------------------------------------

    @Test
    fun `the badge counts the notes that need attention and the sync screen lists them`() {
        services.fill()
        services.connected()
        start()
        tapIcon(resources.getQuantityString(R.plurals.sync_attention, 2, 2))
        waitFor(text(R.string.not_in_drive_explanation))
        tap(R.string.sync_now)
        assertEquals(1, services.sync.started)
        tap(R.string.upload_again)
        waitUntil { services.notes.list().single { it.id == "windows" }.link == null }
        // The first one is the card, the second one an entry of the activity log.
        compose.onAllNodes(hasText(Samples.COPY_NAME, substring = true))[0].performClick()
        waitFor(text(R.string.got_it))
    }

    @Test
    fun `a note that is not in Drive can be deleted from the phone`() {
        services.fill()
        services.connected()
        start()
        tapIcon(resources.getQuantityString(R.plurals.sync_attention, 2, 2))
        tap(R.string.delete_from_phone)
        waitUntil { "Window measurements.txt" !in texts() }
        assertTrue(services.notes.saved().any { it.name == "Window measurements.txt" })
    }

    @Test
    fun `an answer about removals covers exactly the notes that were shown`() {
        services.connected()
        services.removals()
        start()
        waitFor(resources.getQuantityString(R.plurals.banner_removals, 5, 5))
        tap(R.string.decide)
        waitFor("Songs.md")
        // One more note is marked when the finger is already on the button, before the screen can show it.
        val button = compose.onNode(hasText(text(R.string.remove_from_phone)))
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        scenario.onActivity {
            services.note("late", "Late.md", "late", "2026-12-20T10:00:00Z", Mark.REMOVAL_ASKED)
            assertTrue(button())
        }
        waitUntil { services.notes.list().count { it.mark == Mark.REMOVAL_APPROVED } == 5 }
        assertEquals(Mark.REMOVAL_ASKED, services.notes.list().single { it.id == "late" }.mark)
    }

    @Test
    fun `every sync result has its own text`() {
        val results = listOf(SyncResult.Finished(0), SyncResult.Finished(2)) +
            SyncResult.Reason.entries.map { SyncResult.Stopped(it) }
        services.connected()
        start()
        tapIcon(R.string.sync)
        val shown = results.mapTo(HashSet()) { result ->
            services.sync.status.value = SyncStatus(lastRunAt = Samples.NOW, lastResult = result)
            val expected = when (result) {
                SyncResult.Finished(0) -> text(R.string.result_finished)
                is SyncResult.Finished -> resources.getQuantityString(R.plurals.result_some_failed, 2, 2)
                is SyncResult.Stopped -> text(
                    when (result.reason) {
                        SyncResult.Reason.NO_FOLDER -> R.string.result_no_folder
                        SyncResult.Reason.ALREADY_RUNNING -> R.string.result_already_running
                        SyncResult.Reason.CANCELLED -> R.string.result_cancelled
                        SyncResult.Reason.FOLDER_UNAVAILABLE -> R.string.result_folder_unavailable
                        SyncResult.Reason.SIGN_IN_NEEDED -> R.string.result_sign_in_needed
                        SyncResult.Reason.DRIVE_ERROR -> R.string.result_drive_error
                        SyncResult.Reason.STORAGE_ERROR -> R.string.result_storage_error
                    },
                )
            }
            waitFor(expected)
            assertEquals(isShown(text(R.string.sign_in)), result == SyncResult.Stopped(SyncResult.Reason.SIGN_IN_NEEDED))
            expected
        }
        assertEquals(results.size, shown.size)
    }

    @Test
    fun `every kind of event can be shown`() {
        services.connected()
        services.storage.transaction { Event.Kind.entries.forEach { log(Event(Samples.NOW, it, "$it.md", "detail")) } }
        start()
        tapIcon(R.string.sync)
        waitFor("UPLOADED.md")
    }

    // --- trash and versions --------------------------------------------------------------------------------------

    @Test
    fun `the trash has deleted notes and versions of notes that are gone`() {
        services.fill()
        start()
        menu(R.string.trash)
        waitFor("Shopping list.md")
        waitFor(resources.getQuantityString(R.plurals.days_left, 29, 29))
        assertTrue(isShown("Film list.md") && isShown("Birthday menu.md") && isShown("Plant watering.txt"))
        assertFalse(isShown("Lentil soup.md"), "its versions are on its own screen")
        tap("Shopping list.md")
        waitFor("Milk, bread, apples")
        tap(R.string.restore)
        waitUntil { texts()["Shopping list.md"] == "Milk, bread, apples" }
        tap(R.string.open)
        waitUntil { field { it.text.toString() } == "Milk, bread, apples" }
    }

    @Test
    fun `a previous version is restored as a new note`() {
        services.fill()
        start()
        tap("Lentil soup.md")
        menu(R.string.previous_versions)
        waitFor(text(R.string.reason_overwritten))
        tap(R.string.reason_overwritten)
        waitFor("Serves 6.")
        tap(R.string.restore)
        waitUntil { texts()["Lentil soup (2).md"] == "Serves 6." }
        assertEquals(Samples.SOUP_TEXT, texts()["Lentil soup.md"])
    }

    @Test
    fun `a day that has begun counts as left`() {
        val day = 24L * 60 * 60 * 1000
        fun left(age: Long) = Saved("", Saved.Kind.DELETED_ON_PHONE, "", "", "", 0, age).daysLeft
        assertEquals(listOf(30, 30, 29, 1, 0), listOf(0, 1, day, 29 * day + 1, 31 * day).map(::left))
    }

    // --- settings, sign-in and folder ----------------------------------------------------------------------------

    @Test
    fun `settings are applied`() {
        services.fill()
        start()
        waitFor("Serves 4")
        menu(R.string.settings)
        tap(R.string.theme_dark)
        waitUntil { compose.onAllNodes(hasText(text(R.string.theme_dark)) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        node(text(R.string.show_previews)).performScrollTo().performClick()
        tapIcon(R.string.back)
        waitUntil { !isShown("Serves 4") }
    }

    @Test
    fun `sign in, choose a folder and connect`() {
        services.fill()
        services.connection.folders = mapOf(null to listOf(DriveFolder("a", "Documents")), "a" to listOf(DriveFolder("b", "notes")))
        services.connection.plan = FolderChange(emptyList(), services.notes.list())
        start()
        tap(R.string.connect)
        tap(R.string.sign_in_google)
        tap("Documents")
        tap("notes")
        waitFor(text(R.string.no_subfolders))
        tap(R.string.use_this_folder)
        waitFor(resources.getQuantityString(R.plurals.first_folder, 7, 7))
        assertFalse(isShown(text(R.string.others_trash)), "nothing leaves the phone, so there is no question")
        tap(hasClickAction() and hasText(text(R.string.connect_folder)))
        waitUntil { services.connection.changes.isNotEmpty() }
        val change = services.connection.changes.single()
        assertEquals(DriveFolder("b", "notes"), change.folder)
        assertTrue(change.keepOthers)
        assertFalse(change.skipCheck)
        waitFor(text(R.string.message_folder, "notes"))
    }

    @Test
    fun `refused access is explained`() {
        services.connection.failure = DriveException("offline")
        start()
        tap(R.string.connect)
        tap(R.string.sign_in_google)
        waitFor(text(R.string.drive_unreachable))
        services.connection.failure = DriveException("x", cause = OtherAccountException())
        tap(R.string.sign_in_google)
        waitFor(text(R.string.sign_in_other_account))
        services.connection.failure = DriveException("x", cause = GoogleException(CommonStatusCodes.DEVELOPER_ERROR))
        tap(R.string.sign_in_google)
        waitFor(text(R.string.sign_in_not_available))
        services.connection.failure = DriveException("x", cause = GoogleException(CommonStatusCodes.NETWORK_ERROR))
        tap(R.string.sign_in_google)
        waitFor(text(R.string.drive_unreachable))
    }

    @Test
    fun `going up in the folders ends at the screen before`() {
        services.connection.state.value = ConnectionState("anna@example.com", null)
        services.connection.folders = mapOf(null to listOf(DriveFolder("a", "Documents")))
        start()
        tap(R.string.choose_folder)
        tap("Documents")
        waitFor(text(R.string.no_subfolders))
        tapIcon(R.string.back)
        waitFor("Documents")
        tapIcon(R.string.back)
        waitFor(text(R.string.banner_no_folder))
    }

    @Test
    fun `signing out asks about the notes and offers to skip the check only when sign-in is needed`() {
        services.fill()
        services.connected()
        val notes = services.notes.list()
        services.connection.plan = FolderChange(notes.drop(2), notes.take(2))
        start()
        menu(R.string.settings)
        tap(R.string.sign_out)
        waitFor(resources.getQuantityString(R.plurals.confirmed_title, 5, 5))
        node(text(R.string.others_trash)).performScrollTo().performClick()

        val signOut = hasClickAction() and hasText(text(R.string.sign_out))
        services.connection.failure = DriveException("offline")
        compose.onNode(signOut).performScrollTo()
        tap(signOut)
        waitFor(text(R.string.change_unreachable))
        assertFalse(isShown(text(R.string.skip_check)))

        services.connection.failure = DriveException("401", signInNeeded = true)
        compose.onNode(signOut).performScrollTo()
        tap(signOut)
        waitFor(text(R.string.skip_check_explanation))
        node(text(R.string.skip_check)).performScrollTo().performClick()
        waitUntil { services.connection.changes.isNotEmpty() }
        val change = services.connection.changes.single()
        assertEquals(null, change.folder)
        assertFalse(change.keepOthers)
        assertTrue(change.skipCheck)
        waitFor(text(R.string.message_signed_out))
    }

    @Test
    fun `a change of the folder asks again if the notes have changed in the meantime`() {
        services.fill()
        services.connected()
        val notes = services.notes.list()
        services.connection.plan = FolderChange(notes, emptyList())
        services.connection.nextPlan = FolderChange(notes.drop(1), notes.take(1), services.connection.state.value.folder!!.id)
        start()
        menu(R.string.settings)
        tap(R.string.sign_out)
        waitFor(resources.getQuantityString(R.plurals.confirmed_title, 7, 7))
        assertFalse(isShown(text(R.string.others_trash)))

        val signOut = hasClickAction() and hasText(text(R.string.sign_out))
        tap(signOut)
        waitFor(text(R.string.widget_changed))
        assertEquals(emptyList(), services.connection.changes, "the answer was about other notes")
        node(text(R.string.others_trash)).performScrollTo().performClick()
        compose.onNode(signOut).performScrollTo()
        tap(signOut)
        waitUntil { services.connection.changes.isNotEmpty() }
        val change = services.connection.changes.single()
        assertEquals(notes.take(1), change.plan.others)
        assertFalse(change.keepOthers)
        waitFor(text(R.string.message_signed_out))
    }

    private fun tap(matcher: SemanticsMatcher) {
        compose.onNode(matcher).performClick()
        compose.waitForIdle()
    }
}
