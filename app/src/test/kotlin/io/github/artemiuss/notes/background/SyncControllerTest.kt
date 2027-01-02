package io.github.artemiuss.notes.background

import android.database.sqlite.SQLiteFullException
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.sync.SyncResult.Finished
import io.github.artemiuss.notes.sync.SyncResult.Reason
import io.github.artemiuss.notes.sync.SyncResult.Stopped
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SyncControllerTest {
    @get:Rule
    val files = TemporaryFolder()

    /** A process of the app. The engine is replaced by [onRun]; code in it runs "during a run". */
    private inner class Process(test: TestScope) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val job = Job()

        /** Ends last, because a run records its result even when it is cancelled. */
        private val storeJob = Job()
        val scope = CoroutineScope(dispatcher + job)
        val scheduler = FakeScheduler()
        var folder: String? = "folder-1"
        var databaseFails = false
        var time = 1_000_000L
        var runs = 0
        var cleanUps = 0
        var onRun: (isCancelled: () -> Boolean) -> SyncResult = { Finished(0) }
        var onCleanUp: () -> Unit = {}
        val controller = SyncController(
            run = { isCancelled ->
                runs++
                onRun(isCancelled)
            },
            cleanUp = {
                cleanUps++
                onCleanUp()
            },
            hasFolder = {
                if (databaseFails) throw IOException("The database could not be read")
                folder != null
            },
            history = SyncHistory(
                dataStore(files.root.resolve("sync.preferences_pb"), CoroutineScope(dispatcher + storeJob)),
            ),
            scheduler = scheduler,
            scope = scope,
            io = dispatcher,
            now = { time },
        )
        val status get() = controller.status.value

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

    // --- when it runs --------------------------------------------------------------------------------------------

    @Test
    fun `syncNow runs at once`() = test { app ->
        app.onRun = {
            assertTrue(app.status.running)
            Finished(2)
        }
        app.controller.syncNow()
        runCurrent()
        assertEquals(1, app.runs)
        assertEquals(SyncStatus(false, app.time, null, Finished(2)), app.status, "two notes were not synced, so it was no success")
    }

    @Test
    fun `a run in which a note failed does not count as the last successful one`() = test { app ->
        app.controller.sync()
        val success = app.time
        app.time += 5
        app.onRun = { Finished(1) }
        app.controller.sync()
        app.time += 5
        app.onRun = { Stopped(Reason.DRIVE_ERROR) }
        app.controller.sync()
        assertEquals(success, app.status.lastSuccessAt)
        assertEquals(app.time, app.status.lastRunAt)
    }

    @Test
    fun `an edit is synced 5 seconds after the last one`() = test { app ->
        repeat(3) {
            app.controller.noteChanged()
            advanceTimeBy(4_999)
        }
        assertEquals(0, app.runs)
        advanceTimeBy(2)
        assertEquals(1, app.runs)
        assertEquals(3, app.scheduler.afterEdit)
        advanceTimeBy(60_000)
        assertEquals(1, app.runs)
    }

    @Test
    fun `any number of requests during a run lead to one more run`() = test { app ->
        app.onRun = {
            if (app.runs == 1) repeat(3) { app.controller.syncNow() }
            Finished(0)
        }
        app.controller.syncNow()
        runCurrent()
        assertEquals(2, app.runs)
    }

    @Test
    fun `an edit during a run is synced by another run`() = test { app ->
        app.onRun = {
            if (app.runs == 1) app.controller.noteChanged()
            Finished(0)
        }
        app.controller.syncNow()
        runCurrent()
        assertEquals(1, app.runs)
        // The worker must not believe that the first run has sent the edit.
        app.controller.syncEdits()
        assertEquals(2, app.runs)
        app.controller.syncEdits()
        assertEquals(2, app.runs)
    }

    @Test
    fun `the worker after an edit runs if the app has not synced`() = test { app ->
        app.controller.syncEdits()
        assertEquals(1, app.runs)   // a new process does not know what is in Drive
        for (result in listOf(Stopped(Reason.DRIVE_ERROR), Finished(1))) {
            app.controller.noteChanged()
            app.onRun = { result }
            app.controller.sync()
            val before = app.runs
            app.controller.syncEdits()
            assertEquals(before + 1, app.runs)
        }
    }

    @Test
    fun `there are never two runs at the same time`() = runBlocking {
        val active = AtomicInteger()
        val runs = AtomicInteger()
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val controller = SyncController(
            run = {
                assertEquals(1, active.incrementAndGet())
                runs.incrementAndGet()
                Thread.sleep(1)
                active.decrementAndGet()
                Finished(0)
            },
            cleanUp = {},
            hasFolder = { true },
            history = SyncHistory(dataStore(files.root.resolve("threads.preferences_pb"), scope)),
            scheduler = FakeScheduler(),
            scope = scope,
        )
        withContext(Dispatchers.Default) {
            List(100) {
                async {
                    val before = runs.get()
                    if (it % 5 == 0) controller.withoutSync { assertEquals(0, active.get()) }
                    else when (val result = controller.sync()) {
                        Finished(0) -> assertTrue(runs.get() > before)
                        else -> assertEquals(Stopped(Reason.CANCELLED), result)   // by a folder change
                    }
                }
            }.awaitAll()
        }
        assertEquals(Finished(0), controller.sync())
        scope.coroutineContext.job.cancelAndJoin()
        assertFalse(controller.status.value.running)
    }

    // --- status --------------------------------------------------------------------------------------------------

    @Test
    fun `the status is correct after every ending`() = test { app ->
        app.controller.sync()
        val success = app.time
        for (result in (Reason.entries - Reason.ALREADY_RUNNING).map { Stopped(it, "why") }) {
            app.time++
            app.onRun = { result }
            app.controller.sync()
            assertEquals(SyncStatus(false, app.time, success, result), app.status)
        }
    }

    @Test
    fun `an unexpected exception does not end the process`() = test { app ->
        app.onRun = { throw SQLiteFullException("secret") }
        app.controller.syncNow()
        runCurrent()
        assertEquals(Stopped(Reason.STORAGE_ERROR, "SQLiteFullException"), app.status.lastResult)
        assertFalse(app.status.running)
    }

    @Test
    fun `a database that cannot be read does not end the process`() = test { app ->
        app.databaseFails = true
        app.controller.start()
        app.controller.syncNow()
        runCurrent()
        assertTrue(app.scheduler.periodic)
        assertEquals(0, app.runs)
        app.databaseFails = false
        assertEquals(Finished(0), app.controller.sync())
    }

    @Test
    fun `the engine being busy is not a run`() = test { app ->
        app.controller.sync()
        val before = app.status
        app.time++
        app.onRun = { Stopped(Reason.ALREADY_RUNNING) }
        assertEquals(Stopped(Reason.ALREADY_RUNNING), app.controller.sync())
        assertEquals(before, app.status)
    }

    @Test
    fun `without a folder nothing runs`() = test { app ->
        app.folder = null
        app.controller.start()
        app.controller.syncNow()
        runCurrent()
        assertEquals(Stopped(Reason.NO_FOLDER), app.controller.sync())
        assertEquals(0, app.runs)
        assertEquals(SyncStatus(), app.status)
        assertFalse(app.scheduler.periodic)
    }

    @Test
    fun `the last run survives a restart`() = runTest {
        val results = listOf(
            Finished(0), Finished(4), Stopped(Reason.DRIVE_ERROR, "Drive refused the request: 500"),
            Stopped(Reason.SIGN_IN_NEEDED),
        )
        for (result in results) {
            val before = Process(this)
            before.onRun = { result }
            before.controller.sync()
            before.end()

            val after = Process(this)
            assertEquals(SyncStatus(), after.status)
            after.controller.start()
            runCurrent()
            assertEquals(before.status, after.status)
            assertEquals(result, after.status.lastResult)
            assertTrue(after.scheduler.periodic)
            after.end()
        }
    }

    @Test
    fun `a run right after the start keeps the time of the last success`() = runTest {
        val before = Process(this)
        before.controller.sync()
        before.end()
        val after = Process(this)
        after.time += 5
        after.onRun = { Stopped(Reason.DRIVE_ERROR) }
        after.controller.sync()
        assertEquals(before.time, after.status.lastSuccessAt)
        assertEquals(after.time, after.status.lastRunAt)
        after.end()
    }

    // --- stopping ------------------------------------------------------------------------------------------------

    @Test
    fun `a folder change stops the run, and sync continues afterwards`() = test { app ->
        val order = ArrayList<String>()
        app.onRun = { isCancelled ->
            if (app.runs == 1) {
                assertFalse(isCancelled())
                app.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    app.controller.withoutSync { order += "change" }
                }
                assertTrue(isCancelled())
            }
            order += "run"
            if (isCancelled()) Stopped(Reason.CANCELLED) else Finished(0)
        }
        app.controller.syncNow()
        runCurrent()
        assertEquals(listOf("run", "change", "run"), order)
        assertEquals(Finished(0), app.status.lastResult)
    }

    @Test
    fun `a request that waits behind a folder change is not lost`() = test { app ->
        app.controller.withoutSync {
            app.controller.syncNow()
            runCurrent()
            assertEquals(0, app.runs)
        }
        runCurrent()
        assertEquals(1, app.runs)
    }

    @Test
    fun `a failed folder change does not block sync`() = test { app ->
        assertFailsWith<IllegalStateException> { app.controller.withoutSync { error("refused") } }
        assertEquals(Finished(0), app.controller.sync())
    }

    @Test
    fun `a stopped worker hands over to a request that is waiting`() = test { app ->
        lateinit var worker: Job
        app.onRun = { isCancelled ->
            if (app.runs == 1) {
                app.controller.syncNow()
                worker.cancel(CancellationException("stopped by the system"))
                assertTrue(isCancelled())
                Stopped(Reason.CANCELLED)
            } else {
                assertFalse(isCancelled())
                Finished(0)
            }
        }
        worker = app.scope.launch { app.controller.sync() }
        runCurrent()
        assertTrue(worker.isCancelled)
        assertEquals(2, app.runs)
        assertEquals(Finished(0), app.status.lastResult)
    }

    @Test
    fun `a stopped worker leaves a correct status`() = test { app ->
        lateinit var worker: Job
        app.onRun = {
            worker.cancel()
            Stopped(Reason.CANCELLED)
        }
        worker = app.scope.launch { app.controller.sync() }
        runCurrent()
        assertEquals(SyncStatus(false, app.time, null, Stopped(Reason.CANCELLED)), app.status)
    }

    @Test
    fun `a new folder starts with an empty status and a sync`() = test { app ->
        app.onRun = { Stopped(Reason.DRIVE_ERROR) }
        app.controller.sync()
        app.controller.withoutSync {
            app.controller.folderChanged(selected = true)
            assertEquals(SyncStatus(), app.status)
        }
        runCurrent()
        assertEquals(2, app.runs)
        assertTrue(app.scheduler.periodic)

        app.controller.withoutSync {
            app.folder = null
            app.controller.folderChanged(selected = false)
        }
        runCurrent()
        assertEquals(2, app.runs)
        assertFalse(app.scheduler.periodic)
        assertNull(app.status.lastResult)
    }

    // --- clean-up ------------------------------------------------------------------------------------------------

    @Test
    fun `the clean-up runs once a day, also across restarts`() = runTest {
        val day = 24 * 60 * 60 * 1000L
        var app = Process(this)
        suspend fun cleanUpsAfterSync(): Int {
            app.controller.syncNow()
            runCurrent()
            return app.cleanUps
        }
        assertEquals(1, cleanUpsAfterSync())
        app.time += day - 1
        assertEquals(1, cleanUpsAfterSync())
        app.end()

        val time = app.time
        app = Process(this)
        app.time = time
        assertEquals(0, cleanUpsAfterSync())
        app.time++
        assertEquals(1, cleanUpsAfterSync())
        app.time -= 3 * day   // the clock was set back
        assertEquals(2, cleanUpsAfterSync())
        app.end()
    }

    @Test
    fun `a failed clean-up is tried again`() = test { app ->
        app.onCleanUp = { throw SQLiteFullException() }
        app.controller.cleanUpOnceADay()
        app.onCleanUp = {}
        app.controller.cleanUpOnceADay()
        app.controller.cleanUpOnceADay()
        assertEquals(2, app.cleanUps)
    }
}
