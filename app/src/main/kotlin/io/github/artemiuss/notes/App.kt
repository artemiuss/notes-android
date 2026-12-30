package io.github.artemiuss.notes

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.Configuration
import androidx.work.WorkManager
import io.github.artemiuss.notes.background.SyncController
import io.github.artemiuss.notes.background.SyncHistory
import io.github.artemiuss.notes.background.SyncWorkerFactory
import io.github.artemiuss.notes.background.WorkManagerScheduler
import io.github.artemiuss.notes.drive.GoogleDrive
import io.github.artemiuss.notes.google.FolderNames
import io.github.artemiuss.notes.google.GoogleDriveConnection
import io.github.artemiuss.notes.google.GoogleDriveFolders
import io.github.artemiuss.notes.google.GoogleTokens
import io.github.artemiuss.notes.google.PlayServicesAuthorization
import io.github.artemiuss.notes.google.SavedAccount
import io.github.artemiuss.notes.google.SavedFolderAttempts
import io.github.artemiuss.notes.google.SingleToken
import io.github.artemiuss.notes.storage.FileTextStore
import io.github.artemiuss.notes.storage.PhoneEnvironment
import io.github.artemiuss.notes.storage.RoomNotesDatabase
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.SyncEngine
import io.github.artemiuss.notes.ui.AppLock
import io.github.artemiuss.notes.ui.SettingsStore
import io.github.artemiuss.notes.updates.GitHubReleases
import io.github.artemiuss.notes.updates.RELEASED_APP
import io.github.artemiuss.notes.updates.SELF_UPDATE
import io.github.artemiuss.notes.updates.UpdateSource
import io.github.artemiuss.notes.updates.Updates
import io.github.artemiuss.notes.updates.installerFor
import io.github.artemiuss.notes.widget.NoteWidgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Account and sync state. If the file is damaged, the user signs in again; the notes are not in it. */
private val Context.connectionStore: DataStore<Preferences> by preferencesDataStore(
    name = "connection",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

internal val Context.updatesStore: DataStore<Preferences> by preferencesDataStore(
    name = "updates",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** Builds the only instance of each part. Android also starts the process without a screen, for background sync. */
class App : Application(), Configuration.Provider, AppServices {
    override val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val database by lazy { RoomNotesDatabase(this) }
    override val feed: NotesFeed get() = database
    override val notes by lazy { Notes(database, FileTextStore(this), PhoneEnvironment(this)) }

    private val http by lazy { OkHttpClient() }
    private val authorization by lazy { PlayServicesAuthorization(this) }
    private val account by lazy { SavedAccount(connectionStore) }
    private val drive by lazy { GoogleDrive(http, GoogleTokens(authorization, account::readBlocking)) }
    private val engine by lazy { SyncEngine(notes, drive) }

    override val sync: SyncController by lazy {
        SyncController(
            run = { engine.run(it) },   // creates the engine only when it is needed
            cleanUp = { notes.cleanUp() },
            hasFolder = { database.transaction { folderId } != null },
            history = SyncHistory(connectionStore),
            scheduler = WorkManagerScheduler { WorkManager.getInstance(this) },
            scope = appScope,
        )
    }

    override val connection: GoogleDriveConnection by lazy {
        GoogleDriveConnection(
            authorization = authorization,
            account = account,
            emailOf = { token -> GoogleDrive(http, SingleToken(token)).accountEmail() },
            folders = GoogleDriveFolders(drive),
            attempts = SavedFolderAttempts(connectionStore),
            engine = engine,
            database = database,
            folderNames = object : FolderNames {
                override fun name(folderId: String) = database.folder()?.takeIf { it.id == folderId }?.name
                override fun setName(folderId: String, name: String) =
                    database.rememberFolderName(DriveFolder(folderId, name))
            },
            sync = sync,
        )
    }

    val settings by lazy { SettingsStore(this) }
    val widgets by lazy { NoteWidgets(this, this, settings) }
    val lock by lazy { AppLock(settings, appScope, widgets::whileHidden) }

    override fun noteReturned(oldId: String, newId: String) = widgets.follow(oldId, newId)

    /** Has nothing to do with [http], [drive] and the account: a token for Drive must never get to GitHub. */
    override val updates by lazy {
        Updates(
            installed = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty(),
            source = when {
                packageName != RELEASED_APP -> UpdateSource.OWNER
                !SELF_UPDATE -> UpdateSource.STORE
                else -> UpdateSource.GITHUB
            },
            ask = { GitHubReleases().check(it) },
            isDaily = { settings.settings.first().dailyCheck },
            store = updatesStore,
            scope = appScope,
        )
    }

    override val installer by lazy { installerFor(this) }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(SyncWorkerFactory { sync }).build()

    override fun onCreate() {
        super.onCreate()
        sync.start()
        widgets.start()
        installer?.cleanUp()
        appScope.launch {
            try {
                connection.load()
            } catch (_: DriveException) {
                // The database cannot be read. The screens report that themselves.
            }
        }
    }
}
