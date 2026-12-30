package io.github.artemiuss.notes.background

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.sync.SyncResult.Finished
import io.github.artemiuss.notes.sync.SyncResult.Reason
import io.github.artemiuss.notes.sync.SyncResult.Stopped
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncWorkTest {
    @get:Rule
    val files = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private var result: SyncResult = Finished(0)
    private var runs = 0
    private var cleanUps = 0
    private lateinit var controller: SyncController
    private val scheduler = WorkManagerScheduler { WorkManager.getInstance(context) }
    private val factory = SyncWorkerFactory { controller }

    @Before
    fun setUp() {
        controller = SyncController(
            run = {
                runs++
                result
            },
            cleanUp = { cleanUps++ },
            hasFolder = { true },
            history = SyncHistory(dataStore(files.root.resolve("sync.preferences_pb"), scope)),
            scheduler = scheduler,
            scope = scope,
            io = Dispatchers.Unconfined,
        )
        val configuration = Configuration.Builder().setWorkerFactory(factory)
            .setExecutor(SynchronousExecutor()).setTaskExecutor(SynchronousExecutor())
            .setWorkerCoroutineContext(Dispatchers.Unconfined).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, configuration)
    }

    @After
    fun tearDown() {
        scope.cancel()
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    private fun work(name: String): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()

    @Test
    fun `a run planned with a wrong clock is planned again`() {
        val year = 365L * 24 * 60 * 60 * 1000
        scheduler.startPeriodic()
        val first = work(WorkManagerScheduler.PERIODIC).single().id
        scheduler.startPeriodic()
        assertEquals(first, work(WorkManagerScheduler.PERIODIC).single().id)
        // The clock was three years ahead and has been corrected.
        WorkManagerScheduler({ System.currentTimeMillis() - 3 * year }) { WorkManager.getInstance(context) }
            .startPeriodic()
        assertEquals(1, work(WorkManagerScheduler.PERIODIC).count { it.id != first && !it.state.isFinished })
    }

    private fun resultOf(afterEdit: Boolean, attempt: Int = 0): Result = runBlocking {
        TestListenableWorkerBuilder.from(context, SyncWorker::class.java)
            .setWorkerFactory(factory)
            .setInputData(workDataOf(SyncWorker.AFTER_EDIT to afterEdit))
            .setRunAttemptCount(attempt)
            .build().doWork()
    }

    @Test
    fun `the worker after an edit retries only what can get better by itself`() {
        val expected = mapOf(
            Finished(0) to Result.success(),
            Finished(2) to Result.success(),
            Stopped(Reason.NO_FOLDER) to Result.failure(),
            Stopped(Reason.SIGN_IN_NEEDED) to Result.failure(),
            Stopped(Reason.FOLDER_UNAVAILABLE) to Result.failure(),
            Stopped(Reason.DRIVE_ERROR) to Result.retry(),
            Stopped(Reason.STORAGE_ERROR) to Result.retry(),
            Stopped(Reason.CANCELLED) to Result.retry(),
            Stopped(Reason.ALREADY_RUNNING) to Result.retry(),
        )
        assertEquals(Reason.entries.toSet(), expected.keys.filterIsInstance<Stopped>().map { it.reason }.toSet())
        for ((syncResult, workerResult) in expected) {
            controller.noteChanged()
            result = syncResult
            assertEquals(workerResult, resultOf(afterEdit = true), "$syncResult")
        }
        assertEquals(expected.size, runs)
        assertEquals(0, cleanUps)
    }

    @Test
    fun `the worker after an edit gives up after five retries`() {
        result = Stopped(Reason.DRIVE_ERROR)
        assertEquals(Result.retry(), resultOf(afterEdit = true, attempt = 4))
        assertEquals(Result.failure(), resultOf(afterEdit = true, attempt = 5))
    }

    @Test
    fun `the periodic worker never retries before the next period`() {
        for (syncResult in listOf(Finished(0)) + Reason.entries.map { Stopped(it) }) {
            result = syncResult
            assertEquals(Result.success(), resultOf(afterEdit = false), "$syncResult")
        }
        assertEquals(1, cleanUps)
    }

    @Test
    fun `scheduling the periodic worker again changes nothing`() {
        scheduler.startPeriodic()
        val first = work(WorkManagerScheduler.PERIODIC).single()
        repeat(3) { scheduler.startPeriodic() }
        val now = work(WorkManagerScheduler.PERIODIC).single()
        assertEquals(first.id, now.id)
        assertEquals(WorkInfo.State.ENQUEUED, now.state)
        assertEquals(NetworkType.CONNECTED, now.constraints.requiredNetworkType)
        assertEquals(15 * 60_000L, now.periodicityInfo!!.repeatIntervalMillis)
        scheduler.stop()
        assertEquals(WorkInfo.State.CANCELLED, work(WorkManagerScheduler.PERIODIC).single().state)
    }

    @Test
    fun `there is one worker for any number of edits, and it waits for a network`() {
        repeat(3) { scheduler.syncAfterEdit() }
        val info = work(WorkManagerScheduler.AFTER_EDIT).single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)

        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        driver.setInitialDelayMet(info.id)
        assertEquals(0, runs)
        driver.setAllConstraintsMet(info.id)
        assertEquals(1, runs)
        assertEquals(WorkInfo.State.SUCCEEDED, work(WorkManagerScheduler.AFTER_EDIT).single().state)
    }

    @Test
    fun `a failed run after an edit is enqueued again`() {
        result = Stopped(Reason.DRIVE_ERROR)
        scheduler.syncAfterEdit()
        val id = work(WorkManagerScheduler.AFTER_EDIT).single().id
        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        driver.setInitialDelayMet(id)
        driver.setAllConstraintsMet(id)
        val info = work(WorkManagerScheduler.AFTER_EDIT).single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(1, info.runAttemptCount)
    }

    @Test
    fun `the periodic worker stays scheduled after a failed run`() {
        result = Stopped(Reason.SIGN_IN_NEEDED)
        scheduler.startPeriodic()
        val id = work(WorkManagerScheduler.PERIODIC).single().id
        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        driver.setInitialDelayMet(id)
        driver.setPeriodDelayMet(id)
        driver.setAllConstraintsMet(id)
        assertEquals(1, runs)
        assertEquals(WorkInfo.State.ENQUEUED, work(WorkManagerScheduler.PERIODIC).single().state)
    }
}
