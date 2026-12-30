package io.github.artemiuss.notes.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import io.github.artemiuss.notes.ConnectionState
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.DriveException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class NewFolderTest : AppTest() {
    private val connection get() = services.connection

    /** At the list of folders in My Drive. */
    private fun choose() {
        connection.state.value = ConnectionState("anna@example.com", null)
        connection.folders = mapOf(null to listOf(DriveFolder("a", "Documents")))
        start()
        tap(R.string.choose_folder)
        waitFor("Documents")
    }

    private fun name(name: String) = compose.onNode(hasSetTextAction()).performTextReplacement(name)

    private fun create() = compose.onNode(hasClickAction() and hasText(text(R.string.create)))

    private fun ask() {
        tap(R.string.create_folder)
        waitFor(text(R.string.create))
    }

    private fun isAsking() = isShown(text(R.string.create))

    @Test
    fun `a folder is created in My Drive, opened and connected`() {
        choose()
        ask()
        tap(R.string.create)   // with the suggested name
        waitFor(text(R.string.no_subfolders))
        assertEquals(listOf<Pair<String?, String>>(null to text(R.string.create_folder_name)), connection.created)
        assertFalse(isAsking())
        tap(R.string.use_this_folder)
        waitFor(text(R.string.no_notes_affected))
        compose.onNode(hasClickAction() and hasText(text(R.string.connect_folder))).also { it.assertIsEnabled() }
        tapButton(R.string.connect_folder)
        waitUntil { connection.changes.isNotEmpty() }
        assertEquals(DriveFolder("new-1", text(R.string.create_folder_name)), connection.changes.single().folder)
    }

    private fun tapButton(id: Int) {
        val button = compose.onNode(hasClickAction() and hasText(text(id))).fetchSemanticsNode()
        scenario.onActivity { assertTrue(button.config[SemanticsActions.OnClick].action!!()) }
        compose.waitForIdle()
    }

    @Test
    fun `a folder is created in the one that is shown, by the key of the keyboard too`() {
        choose()
        tap("Documents")
        waitFor(text(R.string.no_subfolders))
        ask()
        name("  Mine/2027. ")
        compose.onNode(hasSetTextAction()).performImeAction()
        waitUntil { connection.created.toList() == listOf("a" to "Mine-2027") }
        waitFor("Mine-2027")
        tapIcon(R.string.back)
        waitFor("Mine-2027")   // now in the list of its parent
        waitFor("Documents")
    }

    @Test
    fun `an empty name cannot be used`() {
        choose()
        ask()
        for (empty in listOf("", "   ", "..")) {
            name(empty)
            create().assertIsNotEnabled()
            compose.onNode(hasSetTextAction()).performImeAction()
        }
        name("a")
        create().assertIsEnabled()
        assertEquals(emptyList(), connection.created)
        tap(R.string.cancel)
        waitUntil { !isAsking() }
    }

    @Test
    fun `an existing folder can be opened instead, or another name chosen`() {
        choose()
        ask()
        name("Documents")
        tap(R.string.create)
        waitFor(text(R.string.create_folder_exists, "Documents"))
        assertFalse(isAsking(), "only another name can be created")
        name("Other")
        waitFor(text(R.string.create))
        name("Documents")
        waitUntil { !isAsking() }
        tap(R.string.open)
        waitFor(text(R.string.no_subfolders))
        assertEquals(emptyList(), connection.created)
    }

    @Test
    fun `without a connection or a right the name stays for another attempt`() {
        choose()
        ask()
        name("Mine")
        connection.createFailure = DriveException("offline")
        tap(R.string.create)
        waitFor(text(R.string.create_folder_failed))
        connection.createFailure = DriveException("403", onlyThisFile = true)
        tap(R.string.create)
        waitFor(text(R.string.create_folder_not_allowed))
        connection.createFailure = null
        tap(R.string.create)
        waitFor(text(R.string.no_subfolders))
        assertEquals(listOf<Pair<String?, String>>(null to "Mine"), connection.created)
    }

    @Test
    fun `a sign-in that has expired is asked for, and the question comes back`() {
        choose()
        ask()
        connection.createFailure = DriveException("401", signInNeeded = true)
        tap(R.string.create)
        waitFor(text(R.string.sign_in_explanation))
        connection.createFailure = null
        tap(R.string.sign_in_google)
        waitFor(text(R.string.create))
    }

    @Test
    fun `two quick taps and a rotation while the request runs make one folder`() {
        choose()
        ask()
        name("Mine")
        connection.gate = CompletableDeferred()
        val tap = create().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        scenario.onActivity { repeat(2) { assertTrue(tap()) } }
        compose.waitForIdle()
        create().assertIsNotEnabled()
        scenario.recreate()
        show()
        waitFor(text(R.string.create))
        create().assertIsNotEnabled()
        assertEquals(emptyList(), connection.created)
        connection.gate!!.complete(Unit)
        waitFor(text(R.string.no_subfolders))
        assertEquals(listOf<Pair<String?, String>>(null to "Mine"), connection.created)
    }

    @Test
    fun `closing the question does not open the folder later`() {
        choose()
        ask()
        connection.gate = CompletableDeferred()
        tap(R.string.create)
        tap(R.string.cancel)
        waitUntil { !isAsking() }
        connection.gate!!.complete(Unit)
        pause(1_000)
        waitFor("Documents")
        assertFalse(isShown(text(R.string.no_subfolders)))
    }

    @Test
    fun `after the process has ended the question is back, and nothing is sent by itself`() {
        connection.state.value = ConnectionState("anna@example.com", null)
        val saved = SavedStateHandle()
        connection.gate = CompletableDeferred()
        val before = ConnectViewModel(services, saved, onlySignIn = false)
        before.enter(DriveFolder("a", "Documents"))
        before.askForName()
        before.create("Mine")
        assertNotNull(before.state.value.creation).let { assertEquals(true, it.running) }

        val values = saved.keys().associateWith { saved.get<Any>(it) }
        val after = ConnectViewModel(services, SavedStateHandle(values), onlySignIn = false)
        assertEquals(ConnectViewModel.Creation(), after.state.value.creation)
        assertEquals(listOf(DriveFolder("a", "Documents")), after.state.value.path)
        assertEquals(emptyList(), connection.created)
        after.stopCreating()
        val closed = ConnectViewModel(services, SavedStateHandle(mapOf("creating" to false)), onlySignIn = false)
        assertNull(closed.state.value.creation)
    }
}
