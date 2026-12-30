package io.github.artemiuss.notes.background

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.sync.SyncResult.Reason
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Work that survives the end of the process. */
interface SyncScheduler {
    /** Syncs every 15 minutes. Can be called again without an effect. Blocks. */
    fun startPeriodic()

    /** Syncs once, soon after the last call. */
    fun syncAfterEdit()

    fun stop()
}

/** @param workManager a function, because creating WorkManager needs the [SyncWorkerFactory] */
class WorkManagerScheduler(
    private val now: () -> Long = System::currentTimeMillis,
    private val workManager: () -> WorkManager,
) : SyncScheduler {
    private val network = Constraints(requiredNetworkType = NetworkType.CONNECTED)

    override fun startPeriodic() {
        val work = PeriodicWorkRequestBuilder<SyncWorker>(PERIOD_MINUTES, TimeUnit.MINUTES)
            .setConstraints(network)
            // The first sync does not need a worker.
            .setInitialDelay(PERIOD_MINUTES, TimeUnit.MINUTES)
            .build()
        // The next run may have been planned while the clock was wrong. It could be years away.
        val limit = now() + TimeUnit.MINUTES.toMillis(4 * PERIOD_MINUTES)
        val misplaced = try {
            workManager().getWorkInfosForUniqueWork(PERIODIC).get()
                .any { it.state == WorkInfo.State.ENQUEUED && it.nextScheduleTimeMillis > limit }
        } catch (_: ExecutionException) {
            false
        }
        val policy =
            if (misplaced) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
        workManager().enqueueUniquePeriodicWork(PERIODIC, policy, work)
    }

    override fun syncAfterEdit() {
        val work = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(network)
            // Usually the app syncs by itself before that, and the worker has nothing to do.
            .setInitialDelay(1, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf(SyncWorker.AFTER_EDIT to true))
            .build()
        // KEEP could leave the edit to a worker that is just finishing, or that waits after several failures.
        workManager().enqueueUniqueWork(AFTER_EDIT, ExistingWorkPolicy.REPLACE, work)
    }

    override fun stop() {
        workManager().cancelUniqueWork(PERIODIC)
        workManager().cancelUniqueWork(AFTER_EDIT)
    }

    internal companion object {
        const val PERIODIC = "sync"
        const val AFTER_EDIT = "sync-after-edit"
        const val PERIOD_MINUTES = 15L
    }
}

/** WorkManager saves the name of this class, so it must not be renamed or moved. */
class SyncWorker(
    context: Context,
    parameters: WorkerParameters,
    private val controller: SyncController,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (inputData.getBoolean(AFTER_EDIT, false)) return afterEdit(controller.syncEdits())
        controller.sync()
        controller.cleanUpOnceADay()
        // Whatever happened, the next period tries again.
        return Result.success()
    }

    private fun afterEdit(result: SyncResult): Result = when ((result as? SyncResult.Stopped)?.reason) {
        // Notes that Drive refused are tried again in the next periodic run.
        null -> Result.success()
        // Only the user can change this.
        Reason.NO_FOLDER, Reason.SIGN_IN_NEEDED, Reason.FOLDER_UNAVAILABLE -> Result.failure()
        Reason.DRIVE_ERROR, Reason.STORAGE_ERROR, Reason.CANCELLED, Reason.ALREADY_RUNNING ->
            if (runAttemptCount < RETRIES) Result.retry() else Result.failure()
    }

    internal companion object {
        const val AFTER_EDIT = "after_edit"

        /** The pauses add up to about 15 minutes. After that, the periodic worker is enough. */
        const val RETRIES = 5
    }
}

/** @param controller a function, so that it is created only when a worker starts */
class SyncWorkerFactory(private val controller: () -> SyncController) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? =
        if (workerClassName == SyncWorker::class.java.name) SyncWorker(appContext, workerParameters, controller())
        else null
}
