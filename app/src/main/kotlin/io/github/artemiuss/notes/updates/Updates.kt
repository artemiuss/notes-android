package io.github.artemiuss.notes.updates

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The app that is published on GitHub. A build with another ID, such as the personal one, is another app for Android. */
const val RELEASED_APP = "io.github.artemiuss.mdnotes"

/** Where new versions of this build come from. */
enum class UpdateSource {
    GITHUB,

    /** Whoever has built it. */
    OWNER,

    /** A store that forbids other sources. The app says nothing about new versions then. */
    STORE,
}

/**
 * New versions of the app on GitHub: when to look for them, and which one the user has not heard of yet. Only
 * [UpdateInstaller] downloads something.
 *
 * @param ask looks at GitHub and compares with the installed version. Blocks.
 * @param source if it is not GitHub, nothing is ever asked
 * @param isDaily whether the user wants a check once a day
 * @param store only for this. If it is lost, the user hears of a version twice.
 * @param scope outlives the screens
 */
class Updates(
    private val installed: String,
    val source: UpdateSource,
    private val ask: (installed: String) -> Check,
    private val isDaily: suspend () -> Boolean,
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val isReleased = source == UpdateSource.GITHUB
    private val oneAtATime = Mutex()

    /** In case it cannot be stored. */
    private var answeredAt: Long? = null

    /** A version that was found by a daily check and that the user has not reacted to. */
    val notice: Flow<Release?> = store.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { saved ->
            saved[FOUND]?.takeIf { isReleased && it != saved[SEEN] }?.let(Release::of)?.takeIf { it.isNewerThan(installed) }
        }
        .distinctUntilChanged()

    /** For the button. The user sees the answer at once, so there is no notice about it. */
    suspend fun check(): Check = look().also { if (it is Check.Newer) seen(it.release) }

    /** Before an update. If that fails, the notice stays. */
    suspend fun look(): Check = oneAtATime.withLock { checkAndSave() }

    /**
     * Makes the daily check if it is due. Only while the app is in use: nobody needs to know in the background, and
     * GitHub does not learn when the phone is on.
     */
    fun appOpened() {
        if (!isReleased) return
        scope.launch {
            oneAtATime.withLock {
                val last = answeredAt ?: (read() ?: return@withLock)[ANSWERED_AT]
                // If the clock was set back, waiting for the old time could take years.
                val isDue = last == null || now() - last !in 0 until DAY
                if (isDue && isDaily()) checkAndSave()
            }
        }
    }

    suspend fun seen(release: Release) = write { it[SEEN] = release.tag }

    private suspend fun checkAndSave(): Check {
        require(isReleased)
        val result = withContext(io) { ask(installed) }
        // Without a connection, the next time the app is opened is a better time than tomorrow.
        if (result == Check.Unreachable) return result
        val time = now()
        answeredAt = time
        write {
            it[ANSWERED_AT] = time
            if (result is Check.Newer) it[FOUND] = result.release.tag
            if (result == Check.UpToDate) it.remove(FOUND)   // the release was withdrawn
        }
        return result
    }

    private suspend fun read(): Preferences? = try {
        store.data.first()
    } catch (_: IOException) {
        null
    }

    private suspend fun write(change: (MutablePreferences) -> Unit) {
        try {
            store.edit { change(it) }
        } catch (_: IOException) {
            // Then the same check or notice comes again.
        }
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        val ANSWERED_AT = longPreferencesKey("answered_at")
        val FOUND = stringPreferencesKey("found")
        val SEEN = stringPreferencesKey("seen")
    }
}
