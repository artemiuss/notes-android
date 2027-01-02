package io.github.artemiuss.notes.background

import io.github.artemiuss.notes.SyncControl
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.sync.SyncResult.Reason
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Decides when sync runs. All runs, also those of the workers, go through [sync], so there is never more than one.
 * There must be only one instance per process.
 *
 * @param run SyncEngine.run
 * @param cleanUp Notes.cleanUp
 * @param hasFolder whether a folder is selected. Like the two above, it blocks and runs on [io].
 * @param scope outlives the screens
 */
class SyncController(
    private val run: (isCancelled: () -> Boolean) -> SyncResult,
    private val cleanUp: () -> Unit,
    private val hasFolder: () -> Boolean,
    private val history: SyncHistory,
    private val scheduler: SyncScheduler,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) : SyncControl {
    private val mutableStatus = MutableStateFlow(SyncStatus())
    override val status: StateFlow<SyncStatus> = mutableStatus.asStateFlow()

    private val loading = Mutex()
    private var loaded = false

    /** Held during a run and during a change of the folder. */
    private val gate = Mutex()

    /** Counts the requests. One run answers all requests made before it started. */
    private val requests = AtomicLong()

    // Guarded by the gate.
    private var answered = 0L
    private var answer: SyncResult? = null

    /** How many callers of [withoutSync] are waiting for the gate. */
    private val waiting = AtomicInteger()
    private val interrupted = AtomicBoolean()

    private val edits = AtomicLong()

    /** The value of [edits] up to which everything is in Drive. A new process does not know what is. */
    @Volatile
    private var syncedEdits = -1L

    private val debounceLock = Any()
    private var debounce: Job? = null

    private val cleaning = Mutex()

    /** Must be called when the process starts, also when it was started for a worker. */
    fun start() {
        scope.launch {
            load()
            val folder = withContext(io) {
                try {
                    hasFolder()
                } catch (_: Exception) {
                    true   // The database cannot be read now. Without a folder, the worker does nothing.
                }
            }
            if (folder) scheduler.startPeriodic()
        }
    }

    override fun syncNow() {
        val request = requests.incrementAndGet()
        scope.launch {
            sync(request)
            cleanUpOnceADay()
        }
    }

    override fun noteChanged() {
        edits.incrementAndGet()
        synchronized(debounceLock) {
            debounce?.cancel()
            // syncNow starts its own coroutine, so the next edit cannot cancel a run.
            debounce = scope.launch {
                delay(DEBOUNCE)
                syncNow()
            }
        }
        scheduler.syncAfterEdit()
    }

    /** Waits for a run that started after this call and returns its result. */
    suspend fun sync(): SyncResult = sync(requests.incrementAndGet())

    /** Like [sync], but does nothing if this process has already sent all edits. */
    suspend fun syncEdits(): SyncResult =
        if (syncedEdits == edits.get()) SyncResult.Finished(failed = 0) else sync()

    /**
     * Stops a run and keeps sync from running during [block], which changes the folder or reads what a change would do.
     * Sync continues afterwards.
     */
    suspend fun <T> withoutSync(block: suspend () -> T): T {
        waiting.incrementAndGet()
        var entered = false
        try {
            return gate.withLock {
                entered = true
                waiting.decrementAndGet()
                block()
            }
        } finally {
            if (!entered) waiting.decrementAndGet()
            if (interrupted.getAndSet(false)) syncNow()
        }
    }

    /** Must be called inside [withoutSync] after a folder was selected or, if not [selected], given up. */
    suspend fun folderChanged(selected: Boolean) {
        load()
        // The old status is about the old folder.
        SyncStatus().let {
            mutableStatus.value = it
            history.save(it)
        }
        if (selected) {
            scheduler.startPeriodic()
            syncNow()
        } else {
            scheduler.stop()
        }
    }

    /** Notes.cleanUp counts one day at most in each call, so it must not run more often. */
    suspend fun cleanUpOnceADay() = cleaning.withLock {
        val last = history.lastCleanUp()
        val time = now()
        // If the clock was set back, waiting for the old time could take years.
        if (last != null && time - last in 0 until DAY) return@withLock
        val done = withContext(io) {
            try {
                cleanUp()
                true
            } catch (_: Exception) {
                false   // For example, a full disk. It is tried again after the next run.
            }
        }
        if (done) history.saveCleanUp(time)
    }

    private suspend fun sync(request: Long): SyncResult = gate.withLock {
        answer?.takeIf { answered >= request } ?: runSync()
    }

    private suspend fun runSync(): SyncResult {
        val caller = currentCoroutineContext().job
        // The engine cannot be interrupted, only asked to stop, and its result must be recorded in any case.
        val result = withContext(NonCancellable + io) {
            load()
            val included = requests.get()
            val includedEdits = edits.get()
            val result = guarded { if (hasFolder()) null else SyncResult.Stopped(Reason.NO_FOLDER) }
                ?: runAndRecord { waiting.get() > 0 || !caller.isActive }
            val reason = (result as? SyncResult.Stopped)?.reason
            if (reason == Reason.CANCELLED || reason == Reason.ALREADY_RUNNING) {
                // The requests are not answered. If the caller was cancelled, the next one in line runs.
                if (waiting.get() > 0) interrupted.set(true)
            } else {
                answered = included
                answer = result
                if (result == SyncResult.Finished(failed = 0)) syncedEdits = includedEdits
            }
            result
        }
        caller.ensureActive()
        return result
    }

    private suspend fun runAndRecord(isCancelled: () -> Boolean): SyncResult {
        if (isCancelled()) return SyncResult.Stopped(Reason.CANCELLED)
        mutableStatus.update { it.copy(running = true) }
        var ended = mutableStatus.value.copy(running = false)
        try {
            val result = guarded { run(isCancelled) }!!
            // Then nothing ran.
            if (result != SyncResult.Stopped(Reason.ALREADY_RUNNING)) {
                val time = now()
                ended = SyncStatus(
                    lastRunAt = time,
                    lastSuccessAt = if (result == SyncResult.Finished(failed = 0)) time else ended.lastSuccessAt,
                    lastResult = result,
                )
                history.save(ended)
            }
            return result
        } finally {
            mutableStatus.value = ended
        }
    }

    /** SQLite reports a full disk and the like with runtime exceptions, which must not end the process. */
    private fun guarded(block: () -> SyncResult?): SyncResult? = try {
        block()
    } catch (e: Exception) {
        SyncResult.Stopped(Reason.STORAGE_ERROR, e.javaClass.simpleName)
    }

    private suspend fun load() = loading.withLock {
        if (!loaded) mutableStatus.value = history.status()
        loaded = true
    }

    private companion object {
        val DEBOUNCE = 5.seconds
        const val DAY = 24L * 60 * 60 * 1000
    }
}
