package io.github.artemiuss.notes.updates

import android.annotation.SuppressLint
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import java.io.File
import java.io.IOException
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What an update needs from Android. The methods block. */
interface UpdatePhone {
    /** Whether the user lets this app install apps. */
    val mayInstall: Boolean
    val isMetered: Boolean

    /** What is wrong with the downloaded file, or null. */
    fun check(file: File, release: Release): SelfUpdate.Problem?

    /** Gives the file to Android without installing it. Returns the session. Throws [UpdateException]. */
    fun stage(file: File, apk: Apk): Int

    /** The answers come to [SelfUpdate.answered]. Android ends this process before it reports a success. */
    fun commit(session: Int)

    /** Does nothing if Android has begun with the installation. */
    fun abandon(session: Int)

    /** Whether Android still has the session. It may be about to install it. */
    fun isOpen(session: Int): Boolean

    /** Sessions that an earlier process did not get to install. */
    fun abandonOld()
}

class UpdateException(val problem: SelfUpdate.Problem) : Exception("$problem")

/**
 * One update at a time, from the tap on "Update" to the end of the process. It lives as long as the process, so a rotation
 * or leaving the app does not matter to it. All changes of the state are made on the main thread.
 *
 * @param find asks GitHub for the latest version
 * @param directory only for the downloaded file
 * @param saveTexts returns false if a text could not be saved
 * @param store remembers that the user wants the update while the settings of the phone are open: some Android versions
 * end the process when the permission changes
 */
class SelfUpdate(
    private val phone: UpdatePhone,
    private val find: suspend () -> Check,
    private val download: (Release, File, onProgress: (Long) -> Unit) -> Download,
    private val directory: File,
    private val saveTexts: suspend () -> Boolean,
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) : UpdateInstaller {
    enum class Problem {
        UNREACHABLE, LIMITED, UNREADABLE, NOTHING_NEW, NO_SPACE, WRONG_FILE, WRONG_KEY, NOT_SAVED, DECLINED, BLOCKED,
        INCOMPATIBLE, REFUSED,
    }

    sealed interface State {
        val canBeCancelled: Boolean get() = true

        data object Idle : State

        /** The user has to allow installations in the settings of the phone. */
        data object NotAllowed : State
        data object Asking : State

        /** The network may cost money, so the user has to agree to the download. */
        data class Metered(val release: Release) : State
        data class Downloading(val release: Release, val percent: Int) : State

        /** Downloaded and checked. Goes on when the screen says so with [install]. */
        data class Ready(val release: Release) : State

        /** With [handedOver], it is up to Android, which may end the app at any moment. Then it is too late to cancel. */
        data class Installing(val release: Release, val handedOver: Boolean = false) : State {
            override val canBeCancelled get() = !handedOver
        }

        /** Android wants a confirmation from the user. */
        data class Confirming(val screen: Intent, val wasShown: Boolean = false) : State

        /** The user does not want it any more, but Android may have begun. Nobody can type until that is known. */
        data object Stopping : State {
            override val canBeCancelled get() = false
        }
        data class Failed(val problem: Problem) : State
    }

    private val mutableState = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutableState.asStateFlow()

    private val file get() = directory.resolve("update.apk")
    internal var cleaning: Job? = null
        private set
    private var work: Job? = null
    private var session: Int? = null

    /** Android has the session and may end the app at any moment. */
    private var committed = false

    /** One after another. What was cancelled may still wait for the network, and at its end it deletes the file. */
    private val oneAtATime = Mutex()

    /** Android reports these as failures, but nobody waits for them any more. */
    private val abandoned = HashSet<Int>()

    override fun cleanUp() {
        cleaning = scope.launch(io) {
            directory.deleteRecursively()
            phone.abandonOld()
        }
    }

    override fun start() {
        if (state.value != State.Idle && state.value !is State.Failed) return
        if (phone.mayInstall) return prepare()
        mutableState.value = State.NotAllowed
        run { wish(now()) }
    }

    /** The app is on the screen again. If the user has just given the permission, the update goes on. */
    fun resumed() {
        when (state.value) {
            State.NotAllowed -> if (phone.mayInstall) prepare()
            State.Idle -> run {
                val wishedAt = wishedAt() ?: return@run
                wish(null)
                if (now() - wishedAt in 0..WISH_LASTS && phone.mayInstall && state.value == State.Idle) prepare()
            }
            else -> {}
        }
    }

    private fun prepare() {
        mutableState.value = State.Asking
        run {
            wish(null)
            cleaning?.join()
            when (val check = find()) {
                is Check.Newer -> when {
                    check.release.apk == null -> fail(Problem.UNREADABLE)
                    phone.isMetered -> mutableState.value = State.Metered(check.release)
                    else -> download(check.release)
                }
                Check.UpToDate -> fail(Problem.NOTHING_NEW)
                Check.Unreachable -> fail(Problem.UNREACHABLE)
                Check.Limited -> fail(Problem.LIMITED)
                Check.Unreadable -> fail(Problem.UNREADABLE)
            }
        }
    }

    fun agreeToDownload() {
        val release = (state.value as? State.Metered)?.release ?: return
        mutableState.value = State.Downloading(release, 0)
        run { download(release) }
    }

    @SuppressLint("UsableSpace")   // an ordinary write of a few megabytes does not clear the caches of other apps
    private suspend fun download(release: Release) {
        val apk = checkNotNull(release.apk)
        mutableState.value = State.Downloading(release, 0)
        val problem = withContext(io) {
            val job = currentCoroutineContext().job
            // The file, the copy that Android gets, and the installed app.
            if (!directory.isDirectory && !directory.mkdirs() || directory.usableSpace < 3 * apk.size) return@withContext Problem.NO_SPACE
            val result = download(release, file) { size ->
                job.ensureActive()
                val percent = (100 * size / apk.size).toInt()
                mutableState.update { if (it is State.Downloading) it.copy(percent = percent) else it }
            }
            val problem = when (result) {
                Download.DONE -> phone.check(file, release)
                Download.UNREACHABLE -> Problem.UNREACHABLE
                Download.UNREADABLE -> Problem.UNREADABLE
                Download.WRONG_FILE -> Problem.WRONG_FILE
                Download.NOT_STORED -> Problem.NO_SPACE
            }
            if (problem != null) file.delete()
            problem
        }
        if (problem == null) mutableState.value = State.Ready(release) else fail(problem)
    }

    /**
     * Must be called while the dialog about the update is on the screen: nobody can type any more, and Android may close
     * the app at once.
     */
    fun install() {
        val release = (state.value as? State.Ready)?.release ?: return
        mutableState.value = State.Installing(release)
        run {
            val (new, problem) = withContext(io) {
                try {
                    phone.stage(file, checkNotNull(release.apk)) to null
                } catch (e: UpdateException) {
                    null to e.problem
                } finally {
                    file.delete()
                }
            }
            if (new == null) return@run fail(checkNotNull(problem))
            session = new
            // Right before the end of the process, not earlier.
            if (!saveTexts()) return@run fail(Problem.NOT_SAVED)
            committed = true
            mutableState.value = State.Installing(release, handedOver = true)
            try {
                withContext(io) { phone.commit(new) }
            } catch (e: UpdateException) {
                fail(e.problem)
            }
        }
    }

    /** An answer of Android. [problem] and [confirmation] are null after a success. */
    fun answered(session: Int, problem: Problem?, confirmation: Intent?) {
        if (session in abandoned) return
        // This process may be a new one that knows nothing about the session.
        this.session = session.takeIf { confirmation != null }
        committed = confirmation != null
        // The question comes too late. [cancel] is already giving up the session.
        if (state.value == State.Stopping && confirmation != null) return
        mutableState.value = when {
            confirmation != null -> State.Confirming(confirmation)
            problem != null -> State.Failed(problem)
            else -> State.Idle
        }
    }

    /** The dialog shows the confirmation now. It can be opened again if the user comes back without an answer. */
    fun confirmationShown() {
        (state.value as? State.Confirming)?.let { mutableState.value = it.copy(wasShown = true) }
    }

    fun cancel() {
        if (!state.value.canBeCancelled) return
        work?.cancel()
        val given = session.takeIf { committed }
        mutableState.value = if (given == null) State.Idle else State.Stopping
        work = scope.launch(main) {
            oneAtATime.withLock {
                withContext(NonCancellable) {
                    abandon()
                    withContext(io) { file.delete() }
                    wish(null)
                }
                if (given == null) return@launch
                withTimeoutOrNull(STOPPING_LASTS) { while (withContext(io) { phone.isOpen(given) }) delay(200) }
                mutableState.compareAndSet(State.Stopping, State.Idle)
            }
        }
    }

    private suspend fun fail(problem: Problem) {
        abandon()
        mutableState.value = State.Failed(problem)
    }

    private suspend fun abandon() {
        val old = session
        session = null
        committed = false
        if (old != null) abandoned += old
        withContext(io) {
            if (old != null) phone.abandon(old)
            phone.abandonOld()   // one that was made while the user cancelled
        }
    }

    private fun run(block: suspend () -> Unit) {
        work = scope.launch(main) { oneAtATime.withLock { block() } }
    }

    private suspend fun wishedAt(): Long? = try {
        store.data.first()[WISHED_AT]
    } catch (_: IOException) {
        null
    }

    private suspend fun wish(at: Long?) {
        try {
            store.edit { if (at == null) it.remove(WISHED_AT) else it[WISHED_AT] = at }
        } catch (_: IOException) {
            // Then the user has to tap "Update" again.
        }
    }

    private companion object {
        /** Later, a download would come as a surprise. */
        const val WISH_LASTS = 10L * 60 * 1000

        /** Far longer than an installation. The app must not stay blocked if Android never ends the session. */
        const val STOPPING_LASTS = 2L * 60 * 1000
        val WISHED_AT = longPreferencesKey("update_wished_at")
    }
}
