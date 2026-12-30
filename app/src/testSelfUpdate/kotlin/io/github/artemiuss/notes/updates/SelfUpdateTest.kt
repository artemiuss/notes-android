package io.github.artemiuss.notes.updates

import android.content.Intent
import io.github.artemiuss.notes.RealAppTest
import io.github.artemiuss.notes.ui.Editors
import io.github.artemiuss.notes.ui.MemoryPreferences
import io.github.artemiuss.notes.updates.SelfUpdate.Problem
import io.github.artemiuss.notes.updates.SelfUpdate.State
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

internal const val APK_BYTES = "the new version"

internal fun newRelease(): Release = assertNotNull(Release.of("v0.4.0", APK_BYTES.length.toLong(), "ab".repeat(32)))

/** Android as far as an update sees it. */
class FakePhone : UpdatePhone {
    override var mayInstall = true
    override var isMetered = false
    var problem: Problem? = null
    var stageProblem: Problem? = null
    val staged = CopyOnWriteArrayList<String>()
    val committed = CopyOnWriteArrayList<Int>()
    val abandoned = CopyOnWriteArrayList<Int>()
    var onCommit: () -> Unit = {}

    override fun check(file: File, release: Release): Problem? {
        check(file.readText() == APK_BYTES)
        return problem
    }

    override fun stage(file: File, apk: Apk): Int {
        stageProblem?.let { throw UpdateException(it) }
        staged += file.readText()
        return staged.size
    }

    override fun commit(session: Int) {
        onCommit()
        committed += session
    }

    override fun abandon(session: Int) {
        abandoned += session
    }

    /** Those that Android goes on with, whatever the app says. */
    val open = CopyOnWriteArraySet<Int>()

    override fun isOpen(session: Int) = session in open

    override fun abandonOld() = Unit
}

/** The way from the tap to the installation. */
@RunWith(RobolectricTestRunner::class)
class SelfUpdateTest : RealAppTest() {
    @get:Rule
    val folder = TemporaryFolder()

    private val phone = FakePhone()
    private var check: Check = Check.Newer(newRelease())
    private var result = Download.DONE
    @Volatile private var downloads = 0
    private var saved = true
    private var now = 1_000_000L
    private val store = MemoryPreferences()
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val directory by lazy { folder.root.resolve("update") }
    private var onDownload: ((Long) -> Unit) -> Unit = {}

    /** Another one stands for a new process. */
    private fun process(saveTexts: suspend () -> Boolean = { saved }) = SelfUpdate(
        phone, { check }, { _, file, onProgress ->
            downloads++
            onDownload(onProgress)
            if (result == Download.DONE) file.writeText(APK_BYTES)
            result
        }, directory, saveTexts, store, scope, now = { now },
    )

    @After
    fun stop() = scope.cancel()

    private fun SelfUpdate.waitFor(state: State) = waitUntil { this.state.value == state }

    private fun assertNoFile() = assertEquals(emptyList(), directory.listFiles().orEmpty().toList())

    @Test
    fun `an update is downloaded, checked, handed over and deleted, and installed only when the screen says so`() {
        val update = process()
        update.start()
        update.waitFor(State.Ready(newRelease()))
        assertEquals(emptyList(), phone.staged)
        repeat(2) { update.install() }
        waitUntil { phone.committed.isNotEmpty() }
        assertEquals(listOf(APK_BYTES), phone.staged)
        assertEquals(listOf(1), phone.committed)
        assertNoFile()
        assertEquals(State.Installing(newRelease(), handedOver = true), update.state.value)
        update.cancel()   // too late
        assertEquals(State.Installing(newRelease(), handedOver = true), update.state.value)
        assertEquals(emptyList(), phone.abandoned)
        assertEquals(1, downloads)
    }

    @Test
    fun `two taps make one download`() {
        val update = process()
        val gate = CountDownLatch(1)
        onDownload = { check(gate.await(5, TimeUnit.SECONDS)) }
        repeat(3) { update.start() }
        waitUntil { downloads == 1 }
        update.start()
        gate.countDown()
        update.waitFor(State.Ready(newRelease()))
        assertEquals(1, downloads)
    }

    @Test
    fun `without the permission nothing is downloaded, and it goes on after the user has given it`() {
        phone.mayInstall = false
        val update = process()
        update.start()
        update.resumed()
        assertEquals(State.NotAllowed, update.state.value)
        assertEquals(0, downloads)
        phone.mayInstall = true
        update.resumed()
        update.waitFor(State.Ready(newRelease()))
    }

    @Test
    fun `it goes on too if Android has ended the process because of the permission, but not much later`() {
        phone.mayInstall = false
        process().start()
        waitUntil { store.data.value.asMap().isNotEmpty() }
        phone.mayInstall = true
        now += 60_000
        val restarted = process()
        restarted.resumed()
        restarted.waitFor(State.Ready(newRelease()))
        waitUntil { store.data.value.asMap().isEmpty() }

        phone.mayInstall = false
        process().start()
        waitUntil { store.data.value.asMap().isNotEmpty() }
        phone.mayInstall = true
        now += 60 * 60_000
        val late = process()
        late.resumed()
        waitUntil { store.data.value.asMap().isEmpty() }
        assertEquals(State.Idle, late.state.value)
        assertEquals(1, downloads)
    }

    @Test
    fun `nothing happens by itself when the app is opened`() {
        val update = process()
        repeat(3) { update.resumed() }
        assertEquals(State.Idle, update.state.value)
        assertEquals(0, downloads)
    }

    @Test
    fun `a metered network needs a second yes`() {
        phone.isMetered = true
        val update = process()
        update.start()
        update.waitFor(State.Metered(newRelease()))
        assertEquals(0, downloads)
        repeat(2) { update.agreeToDownload() }
        update.waitFor(State.Ready(newRelease()))
        assertEquals(1, downloads)
    }

    @Test
    fun `every problem stops the update, deletes the file and allows another attempt`() {
        val update = process()
        fun fails(expected: Problem) {
            update.start()
            update.waitFor(State.Failed(expected))
            assertNoFile()
        }
        for ((answer, problem) in listOf(
            Check.UpToDate to Problem.NOTHING_NEW, Check.Unreachable to Problem.UNREACHABLE,
            Check.Limited to Problem.LIMITED, Check.Unreadable to Problem.UNREADABLE,
            Check.Newer(assertNotNull(Release.of("v0.4.0"))) to Problem.UNREADABLE,
        )) {
            check = answer
            fails(problem)
        }
        assertEquals(0, downloads)
        check = Check.Newer(newRelease())
        for ((download, problem) in listOf(
            Download.UNREACHABLE to Problem.UNREACHABLE, Download.UNREADABLE to Problem.UNREADABLE,
            Download.WRONG_FILE to Problem.WRONG_FILE, Download.NOT_STORED to Problem.NO_SPACE,
        )) {
            result = download
            fails(problem)
        }
        result = Download.DONE
        phone.problem = Problem.WRONG_KEY
        fails(Problem.WRONG_KEY)
        phone.problem = null
        assertEquals(emptyList(), phone.staged)

        phone.stageProblem = Problem.NO_SPACE
        update.start()
        update.waitFor(State.Ready(newRelease()))
        update.install()
        update.waitFor(State.Failed(Problem.NO_SPACE))
        assertNoFile()
        assertEquals(emptyList(), phone.committed)
    }

    @Test
    fun `a text that cannot be saved stops the installation`() {
        saved = false
        val update = process()
        update.start()
        update.waitFor(State.Ready(newRelease()))
        update.install()
        update.waitFor(State.Failed(Problem.NOT_SAVED))
        assertEquals(emptyList(), phone.committed)
        assertEquals(listOf(1), phone.abandoned)
        assertNoFile()
    }

    @Test
    fun `a cancelled download leaves nothing, and the next one works`() {
        val update = process()
        val begun = CountDownLatch(1)
        val gate = CountDownLatch(1)
        onDownload = { onProgress ->
            begun.countDown()
            check(gate.await(5, TimeUnit.SECONDS))
            onProgress(1)
        }
        update.start()
        waitUntil { begun.count == 0L }
        update.cancel()
        assertEquals(State.Idle, update.state.value)
        gate.countDown()
        onDownload = {}
        update.start()
        update.waitFor(State.Ready(newRelease()))
        update.cancel()
        waitUntil { directory.listFiles().orEmpty().isEmpty() }
        assertEquals(State.Idle, update.state.value)
        assertEquals(emptyList(), phone.staged)
    }

    @Test
    fun `answers of Android reach the user, but not those about an update that was given up`() {
        val update = process()
        update.start()
        update.waitFor(State.Ready(newRelease()))
        update.install()
        waitUntil { phone.committed.isNotEmpty() }
        val question = Intent("confirm")
        update.answered(1, null, question)
        assertFalse(assertIs<State.Confirming>(update.state.value).wasShown)
        update.confirmationShown()
        assertTrue(assertIs<State.Confirming>(update.state.value).wasShown)
        update.cancel()
        waitUntil { phone.abandoned == listOf(1) }
        update.answered(1, Problem.DECLINED, null)
        update.waitFor(State.Idle)

        val restarted = process()
        restarted.answered(1, null, question)
        assertIs<State.Confirming>(restarted.state.value)
        restarted.answered(1, Problem.DECLINED, null)
        assertEquals(State.Failed(Problem.DECLINED), restarted.state.value)
    }

    @Test
    fun `what a crash has left behind is deleted at the next start`() {
        directory.mkdirs()
        directory.resolve("update.apk").writeText("half")
        process().cleanUp()
        waitUntil { !directory.exists() }
        val real = app.cacheDir.resolve("update").apply { mkdirs() }
        app.installer!!.cleanUp()
        waitUntil { !real.exists() }
    }

    @Test
    fun `what was typed a moment ago is stored when Android gets the update, and is there after the restart`() {
        val activity = start()
        tapIcon(io.github.artemiuss.notes.R.string.new_note)
        waitForText(activity, "")
        field(activity)!!.append("typed just now")
        assertEquals(emptyList(), texts(), "not saved by itself yet")
        var atCommit: List<String>? = null
        phone.onCommit = { atCommit = app.notes.list().map { app.notes.bytes(it.text).decodeToString() } }
        val update = process(saveTexts = { Editors.of(app).saveAll() })
        update.start()
        update.waitFor(State.Ready(newRelease()))
        update.install()
        waitUntil { atCommit != null }
        assertEquals(listOf("typed just now"), atCommit)

        // Android ends the process without another word. Only what is stored counts.
        close(activity)
        val again = start()
        waitUntil { isShown("typed just now") }
        assertEquals(listOf("typed just now"), texts())
        close(again)
    }

    /** Up to Android 11, abandonSession does nothing after the user has agreed. Newer ones do not promise more. */
    @Test
    fun `nobody can type while Android may still end the app`() {
        val update = process()
        update.start()
        update.waitFor(State.Ready(newRelease()))
        update.install()
        waitUntil { phone.committed == listOf(1) }
        update.answered(1, null, Intent("confirm"))
        update.confirmationShown()
        phone.open += 1
        update.cancel()   // "Cancel" or Back, after "Install" in the question of Android
        waitUntil { phone.abandoned == listOf(1) }
        repeat(5) { pause(300); update.cancel(); assertEquals(State.Stopping, update.state.value) }
        update.answered(1, Problem.REFUSED, null)
        phone.open -= 1
        waitUntil { pause(300); update.state.value == State.Idle }
        assertEquals(listOf(1), phone.abandoned)
    }

    /** The download deletes its file when it ends with an exception, and the end of a cancelled one gives up its session. */
    @Test
    fun `a download that was cancelled long ago does not touch the next one`() {
        val gate = CountDownLatch(1)
        val update = SelfUpdate(
            phone, { check }, { _, file, onProgress ->
                if (++downloads == 1) try {
                    check(gate.await(20, TimeUnit.SECONDS))   // a read that waits for the network
                    onProgress(1)
                } finally {
                    file.delete()
                }
                file.writeText(APK_BYTES)
                Download.DONE
            }, directory, { true }, store, scope, now = { now },
        )
        update.start()
        waitUntil { downloads == 1 }
        repeat(2) {
            update.cancel()
            assertEquals(State.Idle, update.state.value)
            update.start()
        }
        pause(300)
        assertEquals(State.Asking, update.state.value)
        assertEquals(1, downloads)
        gate.countDown()
        update.waitFor(State.Ready(newRelease()))
        assertTrue(directory.resolve("update.apk").exists())
        update.install()
        waitUntil { phone.committed == listOf(1) }
        assertEquals(emptyList(), phone.abandoned)
    }
}
