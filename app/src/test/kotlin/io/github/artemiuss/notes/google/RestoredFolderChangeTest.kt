package io.github.artemiuss.notes.google

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.DriveConnection
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.background.FakeScheduler
import io.github.artemiuss.notes.background.SyncController
import io.github.artemiuss.notes.background.SyncHistory
import io.github.artemiuss.notes.sync.Base
import io.github.artemiuss.notes.sync.Link
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.SyncEngine
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.ui.AppTest
import io.github.artemiuss.notes.ui.ChangeFolderScreen
import io.github.artemiuss.notes.ui.ChangeFolderViewModel
import io.github.artemiuss.notes.ui.Editors
import io.github.artemiuss.notes.ui.MemoryPreferences
import java.util.concurrent.CountDownLatch
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Android ended the process while the question about the change of the folder was on the screen. Navigation opens that
 * screen again at once, while App.onCreate is still loading the account and the folder in the background.
 *
 * The connection, the sync controller, the engine, the view model and the screen are the real ones.
 */
@RunWith(RobolectricTestRunner::class)
class RestoredFolderChangeTest : AppTest() {
    private val storage get() = services.storage
    private val loadMayEnd = CountDownLatch(1)

    private fun restoredProcess(): DriveConnection {
        val note = services.notes.create("A.md", "text".toByteArray())
        storage.transaction {
            put(note.copy(link = Link("file-1", Base(note.name, note.text, "rev-1"))))
            folderId = "folder-1"
        }
        val drive = FakeDrive()
        drive.files["file-1"] = RemoteFile("file-1", note.name, note.text, "rev-1", setOf("folder-1"))
        val store = MemoryPreferences()
        val account = SavedAccount(store)
        runBlocking { account.write("one@example.com") }
        val connection = GoogleDriveConnection(
            FakeGoogle(), account, ::emailOf, FakeFolders(), SavedFolderAttempts(store), SyncEngine(services.notes, drive),
            storage,
            object : FolderNames {
                override fun name(folderId: String): String {
                    loadMayEnd.await()   // the database is being opened
                    return "old notes"
                }

                override fun setName(folderId: String, name: String) = Unit
            },
            SyncController(
                run = { SyncResult.Finished(0) },
                cleanUp = {},
                hasFolder = { true },
                history = SyncHistory(store),
                scheduler = FakeScheduler(),
                scope = services.appScope,
            ),
        )
        services.appScope.launch { connection.load() }   // as in App.onCreate
        return connection
    }

    private fun restoreScreen(loadFirst: Boolean): ChangeFolderViewModel {
        val connection = restoredProcess()
        if (loadFirst) {
            loadMayEnd.countDown()
            waitForMain { connection.state.value.folder != null }
        }
        val restored = object : AppServices by services {
            override val connection = connection
        }
        lateinit var change: ChangeFolderViewModel
        scenario = ActivityScenario.launch(ComponentActivity::class.java)
        scenario.onActivity {
            change = ChangeFolderViewModel(restored, Editors(restored), DriveFolder("folder-2", "new notes"))
            it.setContent { MaterialTheme { ChangeFolderScreen(change, SnackbarHostState(), {}, {}, {}) } }
        }
        loadMayEnd.countDown()
        waitUntil { change.state.value.plan != null && !change.state.value.busy }
        compose.waitForIdle()
        // By now everything is known: the old folder, and that the note will leave the phone.
        assertEquals(DriveFolder("folder-1", "old notes"), connection.state.value.folder)
        assertEquals(1, change.state.value.plan!!.confirmed.size)
        return change
    }

    private fun waitForMain(condition: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000
        while (!condition()) {
            check(System.nanoTime() < end) { "It did not happen" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun nothingIsDeleted() = resources.getQuantityString(R.plurals.first_folder, 1, 1)

    /** A control: this one passes. */
    @Test
    fun `the restored question is right if the connection was loaded first`() {
        restoreScreen(loadFirst = true)
        assertFalse(isShown(nothingIsDeleted()))
        waitFor(resources.getQuantityString(R.plurals.confirmed_title, 1, 1))
    }

    @Test
    fun `the restored question says that notes leave the phone`() {
        val change = restoreScreen(loadFirst = false)
        val promised = isShown(nothingIsDeleted())
        compose.onNode(hasClickAction() and hasText(text(if (promised) R.string.connect_folder else R.string.change_folder)))
            .performClick()
        waitUntil { change.state.value.done }
        // The premise: the note really does leave the phone.
        assertEquals(emptyList(), services.notes.list())
        assertEquals(Saved.Kind.FOLDER_CHANGED, services.notes.saved().single().kind)
        assertFalse(promised, "The note went to the app trash, but the screen had said: ${nothingIsDeleted()}")
    }
}
