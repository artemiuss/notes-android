package io.github.artemiuss.notes.google

import android.content.Intent
import io.github.artemiuss.notes.ConnectionState
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.NewFolder
import io.github.artemiuss.notes.background.FakeScheduler
import io.github.artemiuss.notes.background.SyncController
import io.github.artemiuss.notes.background.SyncHistory
import io.github.artemiuss.notes.background.dataStore
import io.github.artemiuss.notes.sync.Base
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.Link
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Pending
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.SyncEngine
import io.github.artemiuss.notes.sync.SyncResult
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val ONE = "one@example.com"
private const val TWO = "two@example.com"

/** With the real sync engine, a database in memory and fakes for Google. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GoogleDriveConnectionTest {
    @get:Rule
    val files = TemporaryFolder()

    private val google = FakeGoogle()
    private val drive = FakeDrive()
    private val folders = FakeFolders()
    private val database = FakeDatabase()
    private val notes = Notes(database, FakeTexts(), FakeEnvironment())
    private val names = object : FolderNames {
        val all = HashMap<String, String>()

        override fun name(folderId: String) = all[folderId]

        var onSetName: () -> Unit = {}

        override fun setName(folderId: String, name: String) {
            onSetName()
            all[folderId] = name
        }
    }

    private inner class Process(test: TestScope, storeDispatcher: CoroutineDispatcher? = null) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val job = Job()

        /** Ends last, because a run records its result even when it is cancelled. */
        private val storeJob = Job()
        val scope = CoroutineScope(dispatcher + job)
        private val storeScope = CoroutineScope((storeDispatcher ?: dispatcher) + storeJob)
        private val store = dataStore(files.root.resolve("app.preferences_pb"), storeScope)
        val account = SavedAccount(store)
        val tokens = GoogleTokens(google, account::readBlocking)
        val scheduler = FakeScheduler()
        val engine = SyncEngine(notes, drive)
        var runs = 0
        var emailFailure: DriveException? = null
        val attempts = SavedFolderAttempts(store)
        val sync = SyncController(
            run = {
                runs++
                SyncResult.Finished(0)
            },
            cleanUp = {},
            hasFolder = { database.folder != null },
            history = SyncHistory(store),
            scheduler = scheduler,
            scope = scope,
            io = dispatcher,
        )
        val connection = GoogleDriveConnection(
            google, account, { token -> emailFailure?.let { throw it } ?: emailOf(token) }, folders,
            attempts, engine, database, names, sync, dispatcher,
        )
        val state get() = connection.state.value

        suspend fun end() {
            job.cancelAndJoin()
            storeJob.cancelAndJoin()
        }
    }

    private fun test(block: suspend TestScope.(Process) -> Unit) = runTest {
        val process = Process(this)
        block(process)
        process.end()
    }

    private suspend fun Process.signInAs(account: String) {
        assertSame(google.screen, connection.signIn())
        assertTrue(connection.finishSignIn(google.choose(account)))
    }

    private suspend fun Process.link(id: String = "folder-1", name: String = "notes") =
        connection.changeFolder(connection.planFolderChange(), DriveFolder(id, name), keepOthers = true)

    /** A note whose text is in Drive. */
    private fun syncedNote(pending: Pending? = null): Note {
        val note = notes.create("A.md", "text".toByteArray())
        val linked = note.copy(link = Link("file-1", Base(note.name, note.text, "rev-1")), pending = pending)
        database.notes[note.id] = linked
        drive.files["file-1"] = RemoteFile("file-1", note.name, note.text, "rev-1", setOf("folder-1"))
        return linked
    }

    // --- sign-in -------------------------------------------------------------------------------------------------

    @Test
    fun `the first sign-in lets the user choose and remembers the account`() = runTest {
        val app = Process(this)
        app.connection.load()
        assertEquals(ConnectionState(null, null), app.state)
        app.signInAs(TWO)
        assertEquals(listOf(null, TWO), google.asked)
        assertEquals(ConnectionState(TWO, null), app.state)
        assertEquals("$TWO 1", app.tokens.current())
        app.end()

        // A worker needs a token before anything has loaded the state. Waiting for it blocks the thread of the test.
        val restarted = Process(this, Dispatchers.IO)
        assertNull(restarted.state.account)
        assertEquals("$TWO 1", restarted.tokens.current())
        restarted.connection.load()
        assertEquals(TWO, restarted.state.account)
        restarted.end()
    }

    @Test
    fun `the user can refuse`() = test { app ->
        assertFalse(app.connection.finishSignIn(null))
        assertFalse(app.connection.finishSignIn(Intent()))
        assertNull(app.state.account)
        assertNull(app.tokens.current())
    }

    @Test
    fun `a token without access to Drive counts as a refusal`() = test { app ->
        app.emailFailure = DriveException("403", signInNeeded = true)
        assertFalse(app.connection.finishSignIn(google.choose(ONE)))
        assertEquals(listOf("$ONE 1"), google.cleared)
        assertNull(app.state.account)
    }

    @Test
    fun `an account that cannot be identified is not used`() = test { app ->
        app.emailFailure = DriveException("offline")
        assertFailsWith<DriveException> { app.connection.finishSignIn(google.choose(ONE)) }
        assertNull(app.state.account)
        google.offline = true
        assertFailsWith<DriveException> { app.connection.signIn() }
    }

    @Test
    fun `an account that Google does not know by its address is refused at once`() = test { app ->
        app.signInAs(ONE)
        val alias = google.choose("alias@example.com")
        assertFailsWith<DriveException> { app.connection.finishSignIn(alias) }
        assertEquals(ONE, app.state.account)
    }

    @Test
    fun `signing in again uses the same account and needs no screen`() = test { app ->
        app.signInAs(ONE)
        app.link()
        runCurrent()
        val before = app.runs
        assertNull(app.connection.signIn())
        runCurrent()
        assertEquals(ONE, google.asked.last())
        assertEquals(before + 1, app.runs)
    }

    @Test
    fun `another account cannot take over a linked folder`() = test { app ->
        app.signInAs(ONE)
        app.link()
        val note = syncedNote()
        runCurrent()
        google.agreed -= ONE
        assertSame(google.screen, app.connection.signIn())

        val e = assertFailsWith<DriveException> { app.connection.finishSignIn(google.choose(TWO)) }
        assertIs<OtherAccountException>(e.cause)
        assertFalse("example.com" in e.stackTraceToString())
        runCurrent()
        assertEquals(ConnectionState(ONE, DriveFolder("folder-1", "notes")), app.state)
        assertEquals(note, database.notes[note.id])
        assertNull(app.tokens.current())   // not a token of the other account
        assertTrue(app.connection.finishSignIn(google.choose(ONE.uppercase())))
        assertEquals(ONE, app.state.account)
    }

    @Test
    fun `without a folder another account may be chosen`() = test { app ->
        app.signInAs(ONE)
        google.agreed -= ONE
        app.signInAs(TWO)
        assertEquals(TWO, app.state.account)
    }

    @Test
    fun `an account removed from the phone can be added again`() = test { app ->
        app.signInAs(ONE)
        google.accounts -= ONE
        assertNull(app.tokens.current())
        assertSame(google.screen, app.connection.signIn())
        assertEquals(listOf(ONE, null), google.asked.takeLast(2))
    }

    // --- folder --------------------------------------------------------------------------------------------------

    @Test
    fun `folders are sorted by name`() = test { app ->
        for (name in listOf("b", "Яблоко", "a", "C")) folders.add(name, name, "parent-1")
        folders.add("other", "other", "parent-2")
        val ids = app.connection.folders("parent-1").map { it.id }
        assertEquals(listOf("a", "b", "C", "Яблоко"), ids)
    }

    @Test
    fun `a selected folder is linked, synced and remembered`() = runTest {
        val app = Process(this)
        app.signInAs(ONE)
        app.link()
        runCurrent()
        assertEquals("folder-1", database.folder)
        assertEquals(1, app.runs)
        assertTrue(app.scheduler.periodic)
        app.end()

        val restarted = Process(this)
        restarted.connection.load()
        assertEquals(ConnectionState(ONE, DriveFolder("folder-1", "notes")), restarted.state)
        restarted.end()
    }

    @Test
    fun `selecting the same folder again keeps the notes`() = test { app ->
        app.signInAs(ONE)
        app.link()
        val note = syncedNote()
        app.link(name = "renamed")
        assertEquals(note, database.notes[note.id])
        assertEquals("renamed", app.state.folder!!.name)
        app.link("folder-2")
        assertEquals(emptyMap(), database.notes)
        assertEquals(1, database.saved.size)
    }

    @Test
    fun `leaving the screen does not cut a folder change in half`() = test { app ->
        app.signInAs(ONE)
        val plan = app.connection.planFolderChange()
        lateinit var screen: Job
        names.onSetName = { screen.cancel() }
        screen = app.scope.launch {
            app.connection.changeFolder(plan, DriveFolder("folder-1", "notes"), keepOthers = true)
        }
        runCurrent()
        assertTrue(screen.isCancelled)
        assertEquals("folder-1", database.folder)
        assertEquals("folder-1", app.state.folder?.id)
        assertTrue(app.scheduler.periodic)
    }

    // --- a new folder --------------------------------------------------------------------------------------------

    private fun created(id: String, name: String) = NewFolder.Created(DriveFolder(id, name))

    private fun exists(id: String, name: String) = NewFolder.Exists(DriveFolder(id, name))

    private suspend fun prepare(app: Process, listsAreBehind: Boolean) {
        folders.all.keys.removeAll { it.startsWith("new-") }
        folders.listsAreBehind = listsAreBehind
        app.signInAs(ONE)
    }

    @Test
    fun `a folder is created in My Drive and in another folder`() = test { app ->
        app.signInAs(ONE)
        assertEquals(created("new-1", "Notes"), app.connection.createFolder(null, "Notes"))
        assertEquals(setOf("my-drive"), folders.all.getValue("new-1").parents)
        assertEquals(created("new-2", "Notes"), app.connection.createFolder("new-1", "Notes"))
        assertEquals(setOf("new-1"), folders.all.getValue("new-2").parents)
        assertNull(app.state.folder, "it is only created, not selected")
    }

    @Test
    fun `a folder with the same name is offered instead`() = test { app ->
        app.signInAs(ONE)
        folders.add("a", "notes", "my-drive")
        folders.add("b", "Мои\u0306 папки", "my-drive")
        folders.add("c", "Elsewhere", "a")
        assertEquals(exists("a", "notes"), app.connection.createFolder(null, "Notes"))
        assertEquals(exists("b", "Мои\u0306 папки"), app.connection.createFolder(null, "Мо\u0439 папки"))
        assertEquals(0, folders.creations)
        assertIs<NewFolder.Created>(app.connection.createFolder(null, "Elsewhere"))
    }

    @Test
    fun `after a lost answer the same folder is found, also when the list does not have it yet`() {
        for (behind in listOf(false, true)) test { app ->
            prepare(app, behind)
            folders.loseAnswer = true
            assertFailsWith<DriveException> { app.connection.createFolder(null, "Notes") }
            assertIs<NewFolder.Created>(app.connection.createFolder(null, "Notes"))
            assertEquals(listOf("Notes"), folders.names(), "behind=$behind")
            app.connection.signOut(app.connection.planFolderChange(), keepOthers = true)   // for the next round
        }
    }

    @Test
    fun `after a restart too`() = runTest {
        folders.listsAreBehind = true
        val app = Process(this)
        app.signInAs(ONE)
        folders.loseAnswer = true
        assertFailsWith<DriveException> { app.connection.createFolder(null, "Notes") }
        app.end()
        val restarted = Process(this)
        assertEquals(created("new-1", "Notes"), restarted.connection.createFolder(null, "Notes"))
        assertEquals(listOf("Notes"), folders.names())
        restarted.end()
    }

    @Test
    fun `an attempt elsewhere in between does not make a second folder`() = test { app ->
        app.signInAs(ONE)
        folders.add("a", "Documents", "my-drive")
        folders.listsAreBehind = true
        folders.loseAnswer = true
        assertFailsWith<DriveException> { app.connection.createFolder(null, "Notes") }
        assertEquals(created("new-2", "Notes"), app.connection.createFolder("a", "Notes"))
        assertEquals(created("new-1", "Notes"), app.connection.createFolder(null, "Notes"))
        assertEquals(listOf("Documents", "Notes"), folders.names())
    }

    @Test
    fun `another name after a lost answer offers the folder that was made, and then makes a new one`() {
        for (behind in listOf(false, true)) test { app ->
            prepare(app, behind)
            folders.loseAnswer = true
            assertFailsWith<DriveException> { app.connection.createFolder(null, "A") }
            assertEquals("A", assertIs<NewFolder.Exists>(app.connection.createFolder(null, "B")).folder.name)
            assertEquals(listOf("A"), folders.names())
            assertEquals("B", assertIs<NewFolder.Created>(app.connection.createFolder(null, "B")).folder.name)
            assertEquals(listOf("A", "B"), folders.names())
            app.connection.signOut(app.connection.planFolderChange(), keepOthers = true)   // for the next round
        }
    }

    @Test
    fun `a request that never arrived is made again`() = test { app ->
        app.signInAs(ONE)
        folders.refusal = DriveException("no answer")
        assertFailsWith<DriveException> { app.connection.createFolder(null, "A") }
        folders.refusal = null
        assertIs<NewFolder.Created>(app.connection.createFolder(null, "B"))
        assertEquals(listOf("B"), folders.names())
    }

    @Test
    fun `several folders one after another are several folders, even if the list is behind`() = test { app ->
        app.signInAs(ONE)
        folders.listsAreBehind = true
        assertEquals(created("new-1", "A"), app.connection.createFolder(null, "A"))
        assertEquals(created("new-1", "A"), app.connection.createFolder(null, "A"), "the same one again")
        assertEquals(created("new-2", "B"), app.connection.createFolder(null, "B"))
        folders.listsAreBehind = false
        assertEquals(exists("new-1", "A"), app.connection.createFolder(null, "A"))
        assertEquals(listOf("A", "B"), folders.names())
    }

    @Test
    fun `a folder that is in the trash or gone by now is made again`() = test { app ->
        app.signInAs(ONE)
        app.connection.createFolder(null, "A")
        folders.all["new-1"] = folders.all.getValue("new-1").copy(trashed = true, explicitlyTrashed = true)
        assertEquals(created("new-2", "A"), app.connection.createFolder(null, "A"))
        assertTrue(folders.all.getValue("new-1").trashed, "it stays in the trash")
    }

    @Test
    fun `two requests at the same time make one folder`() = test { app ->
        app.signInAs(ONE)
        val answers = ArrayList<NewFolder>()
        repeat(2) { app.scope.launch { answers += app.connection.createFolder(null, "Notes") } }
        runCurrent()
        assertEquals(listOf("new-1", "new-1"), answers.map { it.folder.id })
        assertEquals(listOf("Notes"), folders.names())
    }

    @Test
    fun `without a connection, a right or an account nothing is created`() = test { app ->
        assertTrue(assertFailsWith<DriveException> { app.connection.createFolder(null, "A") }.signInNeeded)
        app.signInAs(ONE)
        folders.offline = true
        assertFailsWith<DriveException> { app.connection.createFolder(null, "A") }
        folders.offline = false
        folders.refusal = DriveException("403", onlyThisFile = true)
        assertTrue(assertFailsWith<DriveException> { app.connection.createFolder(null, "A") }.onlyThisFile)
        assertEquals(emptyList(), folders.names())
    }

    @Test
    fun `an ID is not used for another account, and signing out forgets it`() = test { app ->
        app.signInAs(ONE)
        folders.refusal = DriveException("no answer")
        assertFailsWith<DriveException> { app.connection.createFolder(null, "A") }
        folders.refusal = null
        google.agreed -= ONE
        app.signInAs(TWO)
        assertEquals(created("new-2", "A"), app.connection.createFolder(null, "A"))
        app.connection.signOut(app.connection.planFolderChange(), keepOthers = true)
        assertNull(app.attempts.read(TWO, "root"))
    }

    @Test
    fun `a folder that was moved away is not taken for a new one here`() = test { app ->
        app.signInAs(ONE)
        folders.add("a", "Archive", "my-drive")
        assertEquals(created("new-1", "Notes"), app.connection.createFolder(null, "Notes"))
        folders.all["new-1"] = folders.all.getValue("new-1").copy(parents = setOf("a"))   // moved in Drive
        val answers = List(2) { app.connection.createFolder(null, "Notes") }
        assertEquals(listOf("Archive", "Notes"), folders.names(), "$answers")
    }

    // --- sign-out ------------------------------------------------------------------------------------------------

    @Test
    fun `after signing out the user is asked for an account again`() = test { app ->
        app.signInAs(ONE)
        app.link()
        syncedNote()
        app.connection.signOut(app.connection.planFolderChange(), keepOthers = true)
        runCurrent()
        assertEquals(ConnectionState(null, null), app.state)
        assertEquals(emptyMap(), database.notes)
        assertFalse(app.scheduler.periodic)
        assertNull(app.tokens.current())

        // Google still has the old access and must not use it without asking.
        assertTrue(ONE in google.agreed)
        google.asked.clear()
        app.signInAs(TWO)
        assertNull(google.asked.first())
        assertEquals(TWO, app.state.account)
        assertNull(app.state.folder)
    }

    @Test
    fun `signing out works when the old account cannot be reached`() = test { app ->
        app.signInAs(ONE)
        app.link()
        val note = syncedNote(Pending.Update(listOf("sent"), setOf("rev-1")))
        google.offline = true
        drive.offline = true
        val plan = app.connection.planFolderChange()
        assertEquals(listOf(note), plan.others)

        assertFailsWith<DriveException> { app.connection.signOut(plan, keepOthers = true) }
        assertEquals(ConnectionState(ONE, DriveFolder("folder-1", "notes")), app.state)
        assertEquals(note, database.notes[note.id])

        app.connection.signOut(plan, keepOthers = true, skipCheck = true)
        assertEquals(ConnectionState(null, null), app.state)
        assertEquals(note.copy(link = null, pending = null), database.notes[note.id])
    }
}
