package io.github.artemiuss.notes.ui
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.FolderChange
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.note
import io.github.artemiuss.notes.ui.Samples.removals
import io.github.artemiuss.notes.ui.Samples.saved
import io.github.artemiuss.notes.updates.Check
import io.github.artemiuss.notes.updates.Release
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Every screen in every look. `./gradlew :app:recordRoborazziDebug` writes the images to
 * app/build/outputs/roborazzi. In a normal test run, this only checks that the screens can be reached.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ScreenshotTest(private val language: String, private val dark: Boolean, private val large: Boolean) : AppTest() {
    @Before
    fun look() {
        RuntimeEnvironment.setQualifiers("+$language-${if (dark) "night" else "notnight"}")
        RuntimeEnvironment.setFontScale(if (large) 1.5f else 1f)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun shoot(screen: String) {
        compose.waitForIdle()
        val look = "$language-${if (dark) "dark" else "light"}${if (large) "-large" else ""}"
        captureScreenRoboImage("build/outputs/roborazzi/$screen-$look.png")
    }

    @Test
    fun notes() {
        services.fill()
        services.connected()
        start()
        waitFor("Serves 4")
        waitFor("Kitchen 120")
        shoot("list")
        tapIcon(R.string.search)
        compose.onNode(hasSetTextAction()).performTextInput(if (language == "ru") "ОГОРОД" else "DAYS")
        compose.waitUntil { !isShown("Lentil soup.md") && isShown(if (language == "ru") "План огорода.md" else "Packing list.md") }
        shoot("search")
        tapIcon(R.string.close_search)

        tap("Lentil soup.md")
        field { it.requestFocus(); it.setSelection(it.length()) }
        pause(500)   // the text scrolls smoothly to the cursor
        shoot("editor")
        field { it.append("!") }
        tapIcon(R.string.back)
        shoot("save-question")
        tap(R.string.cancel)
        tapIcon(R.string.undo)
        tapIcon(R.string.more_options)
        shoot("editor-menu")
        tap(R.string.rename)
        shoot("rename")
        tap(R.string.cancel)
        tapIcon(R.string.more_options)
        tap(R.string.previous_versions)
        waitFor(text(R.string.versions_hint))
        shoot("versions")
        tap(R.string.reason_previous_version)
        waitFor("Serves 2")
        shoot("saved-text")
        tapIcon(R.string.back)
        tapIcon(R.string.back)
        tapIcon(R.string.back)

        tap(Samples.COPY_NAME)
        waitFor(text(R.string.got_it))
        shoot("editor-conflict")
        tapIcon(R.string.back)

        tapIcon(resources.getQuantityString(R.plurals.sync_attention, 2, 2))
        waitFor(text(R.string.upload_again))
        shoot("sync")
        tapIcon(R.string.back)

        tapIcon(R.string.more_options)
        tap(R.string.trash)
        waitFor("Shopping list.md")
        shoot("trash")
        tapIcon(R.string.back)

        tapIcon(R.string.more_options)
        tap(R.string.settings)
        waitFor(text(R.string.account))
        shoot("settings")
        tap(R.string.font)
        waitFor("JetBrains Mono")
        shoot("fonts")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText("PT Serif"))
        shoot("fonts-end")
        tap(R.string.cancel)
        node(text(R.string.font_sample)).performScrollTo()
        shoot("settings-text")
        node(text(R.string.licenses)).performScrollTo()
        shoot("settings-end")
        tap(R.string.licenses)
        shoot("licenses")
    }

    @Test
    fun widgetNote() {
        services.fill()
        scenario = ActivityScenario.launch(ComponentActivity::class.java)
        scenario.onActivity { it.setContent { ChooseNote(services, settings, lock, screenLock, onClose = {}) { _, _ -> } } }
        waitFor("Serves 4")
        waitFor("Помидоры")
        shoot("widget-note")
    }

    @Test
    fun compact() {
        services.fill()
        services.connected()
        runBlocking { settings.update { it.copy(density = ListDensity.COMPACT) } }
        start()
        waitFor("Serves 4")
        waitFor("Помидоры")
        shoot("compact-list")
        runBlocking { settings.update { it.copy(separators = true, listTypeface = NoteTypeface.IBM_PLEX_MONO) } }
        shoot("compact-list-lines")
        runBlocking { settings.update { it.copy(density = ListDensity.COMFORTABLE) } }
        shoot("list-lines")
        runBlocking { settings.update { it.copy(density = ListDensity.COMPACT, separators = false, listTypeface = NoteTypeface.SANS) } }
        tapIcon(resources.getQuantityString(R.plurals.sync_attention, 2, 2))
        waitFor(text(R.string.upload_again))
        shoot("compact-sync")
        tapIcon(R.string.back)
        tapIcon(R.string.more_options)
        tap(R.string.trash)
        waitFor("Shopping list.md")
        shoot("compact-trash")
    }

    /** Every look of the text itself. */
    @Test
    fun noteText() {
        services.connected()
        services.note("table", "Table.md", TABLE, "2026-12-29T14:18:00Z")
        services.saved("old", Saved.Kind.PREVIOUS_VERSION, "Table.md", TABLE, 0, "table")
        start()
        for (typeface in NoteTypeface.entries) for (wrap in listOf(true, false)) {
            runBlocking { settings.update { it.copy(typeface = typeface, wrapLines = wrap) } }
            val name = "${typeface.name.lowercase()}-${if (wrap) "wrap" else "nowrap"}"
            tap("Table.md")
            field { }
            shoot("text-$name")
            tapIcon(R.string.more_options)
            if (typeface == NoteTypeface.MONOSPACE) shoot("menu-$name")
            tap(R.string.previous_versions)
            tap(R.string.reason_previous_version)
            waitFor("Кавун")
            shoot("read-only-$name")
            repeat(3) { tapIcon(R.string.back) }
        }
    }

    @Test
    fun withoutDrive() {
        start()
        waitFor(text(R.string.no_notes))
        shoot("empty")
        tap(R.string.connect)
        shoot("sign-in")
    }

    @Test
    fun problems() {
        services.fill()
        services.connected()
        services.removals()
        services.storage.texts.remove(services.notes.list().single { it.id == "packing" }.text)
        services.sync.status.value = SyncStatus(
            lastRunAt = Samples.NOW, lastSuccessAt = Samples.NOW - 20 * 3_600_000L,
            lastResult = SyncResult.Stopped(SyncResult.Reason.SIGN_IN_NEEDED),
        )
        start()
        waitFor(text(R.string.state_damaged))
        shoot("list-removals")
        tap(R.string.decide)
        waitFor(text(R.string.keep_and_upload))
        shoot("sync-problems")
        tapIcon(R.string.back)
        services.storage.diskFull = true
        tap("Lentil soup.md")
        field { it.append("!") }
        waitFor(text(R.string.save_failed))
        shoot("editor-not-saved")
    }

    @Test
    fun changeFolder() {
        services.fill()
        services.connected()
        val notes = services.notes.list()
        services.connection.plan = FolderChange(notes.drop(2), notes.take(2))
        services.connection.folders = mapOf(
            null to listOf(DriveFolder("a", "Documents"), DriveFolder("b", "Photos"), DriveFolder("c", "Заметки")),
        )
        start()
        waitFor("Serves 4")
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        tap(R.string.folder)
        waitFor("Documents")
        shoot("folders")
        tap("Заметки")
        waitFor(text(R.string.no_subfolders))
        tap(R.string.use_this_folder)
        waitFor(text(R.string.others_trash))
        shoot("change-folder")
        services.connection.failure = DriveException("401", signInNeeded = true)
        compose.onNode(hasClickAction() and hasText(text(R.string.change_folder))).performScrollTo().performClick()
        waitFor(text(R.string.skip_check))
        node(text(R.string.skip_check)).performScrollTo()
        shoot("change-folder-sign-in")
    }

    @Test
    fun newFolder() {
        val name = resources.getString(R.string.create_folder_name)
        services.connected()
        services.connection.folders = mapOf(null to listOf(DriveFolder("a", "Documents"), DriveFolder("b", name)))
        start()
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        tap(R.string.folder)
        waitFor("Documents")
        tap(R.string.create_folder)
        shoot("new-folder")
        tap(R.string.create)
        waitFor(text(R.string.create_folder_exists, name))
        shoot("new-folder-exists")
        services.connection.createFailure = DriveException("offline")
        compose.onNode(hasSetTextAction()).performTextReplacement("Mine")
        tap(R.string.create)
        waitFor(text(R.string.create_folder_failed))
        shoot("new-folder-failed")
        services.connection.createFailure = null
        tap(R.string.create)
        waitFor(text(R.string.no_subfolders))
        shoot("new-folder-open")
    }

    @Test
    fun updates() {
        services.fill()
        services.connected()
        services.latest = Check.Newer(Release.of("v0.4.0")!!)
        runBlocking { settings.update { it.copy(dailyCheck = true) } }
        start()
        waitFor("Serves 4")
        services.updates.appOpened()
        waitFor(text(R.string.updates_open))
        shoot("list-update")
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.licenses)).performScrollTo()
        shoot("settings-updates")
        tap(R.string.updates_check)
        waitFor(text(R.string.updates_open))
        node(text(R.string.licenses)).performScrollTo()
        shoot("settings-updates-found")
    }

    @Test
    fun pinsAndSettings() {
        services.fill()
        services.connected()
        runBlocking { settings.update { it.copy(pinned = setOf("books", Samples.COPY)) } }
        start()
        waitFor("Serves 4")
        waitFor("Kitchen 120")
        shoot("list-pinned")
        node("Lentil soup.md").performTouchInput { longClick() }
        shoot("list-menu")
        tap(R.string.pin)
        waitUntil { !isShown(text(R.string.pin)) }
        tapIcon(R.string.search)
        compose.onNode(hasSetTextAction()).performTextInput("pack")
        waitUntil { !isShown("Lentil soup.md") && isShown("Packing list.md") }
        shoot("search-names")
        tapIcon(R.string.close_search)
        runBlocking { settings.update { it.copy(density = ListDensity.COMPACT) } }
        waitUntil { !isShown(text(R.string.state_synced)) }
        shoot("compact-list-pinned")
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.app_lock)).performScrollTo()
        shoot("settings-app")
        screenLock.isSet = false
        node(text(R.string.source_code)).performScrollTo()
        tap(R.string.app_lock)
        shoot("settings-no-screen-lock")
    }

    @Test
    fun locked() {
        services.fill()
        runBlocking { settings.update { it.copy(appLock = true) } }
        start()
        waitFor(text(R.string.unlock))
        shoot("locked")
    }

    companion object {
        private val TABLE = """
            Русский: съешь ещё этих мягких французских булок.
            Українська: ґанок, їжак, Європа, об’єкт, Ґудзик і хліб.

            | Товар     | Ціна  | Note      |
            |-----------|-------|-----------|
            | Кавун     | 25 ₴  | sweet     |
            | Ґрунт     | 140 ₴ | for pots  |
            | Їжа, fish | 90 ₴  | -> fridge |

            Табуляция:
            яблоко>12>шт
            їжак>3>шт
            fig>100>kg

            a != b, x -> y, i >= 0, === fi fl
        """.trimIndent().replace(Regex("(?<=[\\p{L}\\d])>"), "\t")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1} large={2}")
        fun looks(): List<Array<Any>> = listOf("en", "ru").flatMap { language ->
            listOf(false, true).flatMap { dark -> listOf(false, true).map { arrayOf<Any>(language, dark, it) } }
        }
    }
}
