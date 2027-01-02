package io.github.artemiuss.notes.storage

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.flow.Flow

@Database(
    entities = [NoteRow::class, SavedRow::class, EventRow::class, FolderRow::class, FolderNameRow::class],
    version = 2,
    autoMigrations = [AutoMigration(from = 1, to = 2)],   // a mark that waits behind another one
)
internal abstract class NotesRoom : RoomDatabase() {
    abstract fun dao(): NotesDao

    companion object {
        /** There must never be a destructive migration here: [KeepDamagedDatabase] explains why. */
        fun build(context: Context, name: String): NotesRoom =
            Room.databaseBuilder(context, NotesRoom::class.java, name)
                // With the default, WAL, Android 9 and later commit without fsync, and a power cut can undo a saved
                // note. A rollback journal also means one connection, so the setting in DurableCommits covers it all.
                .setJournalMode(JournalMode.TRUNCATE)
                .openHelperFactory(KeepDamagedDatabase)
                .addCallback(DurableCommits)
                .build()
    }
}

@Dao
internal interface NotesDao {
    @Query("SELECT * FROM notes ORDER BY rowid")
    fun notes(): List<NoteRow>

    @Query("SELECT * FROM notes WHERE id = :id")
    fun note(id: String): NoteRow?

    @Upsert
    fun put(note: NoteRow)

    @Query("DELETE FROM notes WHERE id = :id")
    fun removeNote(id: String)

    @Query("SELECT * FROM saved ORDER BY rowid")
    fun saved(): List<SavedRow>

    @Upsert
    fun put(saved: SavedRow)

    @Query("DELETE FROM saved WHERE id = :id")
    fun removeSaved(id: String)

    @Insert
    fun add(event: EventRow)

    @Query("DELETE FROM events WHERE number <= (SELECT number FROM events ORDER BY number DESC LIMIT 1 OFFSET :count)")
    fun keepNewestEvents(count: Int)

    @Query("SELECT folderId FROM folder")
    fun folderId(): String?

    @Upsert
    fun put(folder: FolderRow)

    @Query("DELETE FROM folder")
    fun removeFolder()

    @Query("SELECT name FROM folder_names WHERE folderId = :folderId")
    fun folderName(folderId: String): String?

    @Upsert
    fun put(name: FolderNameRow)

    @Query("DELETE FROM folder_names WHERE :folderId IS NULL OR folderId != :folderId")
    fun removeOtherFolderNames(folderId: String?)

    @Query("SELECT * FROM notes WHERE NOT deleted ORDER BY rowid")
    fun watchVisibleNotes(): Flow<List<NoteRow>>

    @Query("SELECT * FROM saved ORDER BY savedAt DESC, rowid DESC")
    fun watchSaved(): Flow<List<SavedRow>>

    @Query("SELECT * FROM events ORDER BY number DESC")
    fun watchEvents(): Flow<List<EventRow>>
}

/** Makes a commit return only after the data is on disk, whatever defaults the manufacturer has chosen. */
private object DurableCommits : RoomDatabase.Callback() {
    private const val FULL = "2"

    override fun onOpen(db: SupportSQLiteDatabase) {
        val journal = db.pragma("journal_mode = TRUNCATE")
        if (db.pragma("synchronous") != FULL) db.execSQL("PRAGMA synchronous = FULL")
        if (journal != "truncate" || db.pragma("synchronous") != FULL) {
            throw SQLiteException("The database cannot save durably")
        }
    }
}

internal fun SupportSQLiteDatabase.pragma(pragma: String): String =
    query("PRAGMA $pragma").use { if (it.moveToFirst()) it.getString(0) else "" }

/**
 * By default a damaged database file is deleted and replaced by an empty one. With an empty database, the next cleanup
 * would remove every text as unused. Here the file stays, and every use of it fails.
 */
private object KeepDamagedDatabase : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val callback = configuration.callback
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(object : SupportSQLiteOpenHelper.Callback(callback.version) {
                    override fun onConfigure(db: SupportSQLiteDatabase) = callback.onConfigure(db)
                    override fun onCreate(db: SupportSQLiteDatabase) = callback.onCreate(db)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                        callback.onUpgrade(db, oldVersion, newVersion)
                    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                        callback.onDowngrade(db, oldVersion, newVersion)
                    override fun onOpen(db: SupportSQLiteDatabase) = callback.onOpen(db)
                    override fun onCorruption(db: SupportSQLiteDatabase) = Unit
                })
                .build(),
        )
    }
}
