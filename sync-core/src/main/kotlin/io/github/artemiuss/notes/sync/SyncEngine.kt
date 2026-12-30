package io.github.artemiuss.notes.sync

import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

public sealed interface SyncResult {
    /** The run reached the end. [failed] counts notes that Drive refused; they are tried again next time. */
    public data class Finished(val failed: Int) : SyncResult

    /** Some or all notes were not synced. They keep their state and the next run continues. */
    public data class Stopped(val reason: Reason, val message: String? = null) : SyncResult

    public enum class Reason {
        NO_FOLDER, ALREADY_RUNNING, CANCELLED, FOLDER_UNAVAILABLE, SIGN_IN_NEEDED, DRIVE_ERROR, STORAGE_ERROR,
    }
}

/** What changing the folder would do. [confirmed] texts are in Drive now, [others] may exist only on the phone. */
public data class FolderChange(val confirmed: List<Note>, val others: List<Note>)

/**
 * Brings the notes on the phone and the Drive folder together. The rules are in section 6 of docs/SPEC.md.
 *
 * There must be only one instance per database. All methods block, and the folder methods wait for a running sync.
 */
public class SyncEngine(private val notes: Notes, private val drive: Drive) {
    private val lock = ReentrantLock()

    /** What failed in the last run. A file that can never be read would otherwise fill the activity log. */
    private var reported = emptySet<Pair<String, String?>>()

    public fun run(isCancelled: () -> Boolean = { false }): SyncResult {
        if (lock.isHeldByCurrentThread || !lock.tryLock()) return stopped(SyncResult.Reason.ALREADY_RUNNING)
        val failures = mutableSetOf<Pair<String, String?>>()
        var pass: SyncPass? = null
        try {
            val folderId = notes.read { folderId } ?: return stopped(SyncResult.Reason.NO_FOLDER)
            var passes = 0
            var removed = 0
            do {
                pass = SyncPass(notes, drive, folderId, isCancelled, removed, reported + failures)
                pass.run()
                removed = pass.removed
                failures += pass.failures
            } while (pass.again && ++passes < MAX_PASSES)
            reported = emptySet()   // what has worked by now is news if it fails again
            return SyncResult.Finished(pass.failed)
        } catch (_: CancelledException) {
            return stopped(SyncResult.Reason.CANCELLED)
        } catch (_: FolderUnavailableException) {
            return stopped(SyncResult.Reason.FOLDER_UNAVAILABLE)
        } catch (e: DriveException) {
            val reason = if (e.signInNeeded) SyncResult.Reason.SIGN_IN_NEEDED else SyncResult.Reason.DRIVE_ERROR
            return stopped(reason, e.message)
        } catch (e: IOException) {
            return stopped(SyncResult.Reason.STORAGE_ERROR, e.message)
        } finally {
            reported += failures + pass?.failures.orEmpty()
            lock.unlock()
        }
    }

    /** Checks every note in Drive before the folder or account is changed. Changes nothing. */
    public fun planFolderChange(): FolderChange = lock.withLock {
        var unreachable = !isFolderThere()
        val (confirmed, others) = notes.list().partition { note ->
            try {
                !unreachable && isInDrive(note)
            } catch (e: DriveException) {
                // The other requests would fail too, each of them after several attempts.
                if (!e.onlyThisFile) unreachable = true
                false
            }
        }
        // Also after the files, because the folder may have gone to the trash since the first look.
        if (confirmed.isEmpty() || isFolderThere()) FolderChange(confirmed, others) else FolderChange(emptyList(), confirmed + others)
    }

    private fun isFolderThere(): Boolean = try {
        folderExists()
    } catch (_: DriveException) {
        false
    }

    /** The files of a folder that was just moved to the trash may still look as if they were there. */
    private fun folderExists(): Boolean = notes.read { folderId }?.let { drive.get(it)?.trashed == false } == true

    private fun isInDrive(note: Note): Boolean {
        val fileId = note.link?.fileId ?: return false
        return note.pending == null && drive.get(fileId)?.let { !it.trashed && it.text == note.text } == true
    }

    /**
     * Closes the old link and selects [folderId]. Confirmed notes leave the phone through the app trash. The others
     * stay and are created in the new folder, or go to the app trash if [keepOthers] is false. A note changed after
     * [plan] was made always stays.
     *
     * Throws [DriveException] and leaves the folder as it was if an unfinished upload cannot be checked yet: it may
     * have overwritten a foreign edit, and after the change nothing would look for it. [skipCheck] is for a user who
     * has been told this and cannot sign in to the old account any more.
     */
    public fun changeFolder(
        plan: FolderChange,
        folderId: String?,
        keepOthers: Boolean,
        skipCheck: Boolean = false,
    ): Unit = lock.withLock {
        val oldFolderId = notes.read { this.folderId }
        if (oldFolderId != null && !skipCheck) SyncPass(notes, drive, oldFolderId).finishUploads()
        val planned = (plan.confirmed + plan.others).associateBy { it.id }
        // A sync after the plan may have brought more notes of the old folder. They must not go to the new one.
        val newer = notes.list().filter { it.link != null && !it.isAsIn(planned[it.id]) }
        // Without such notes, Drive is not asked, so that the user can also sign out without a connection.
        val exists = !skipCheck && (plan.confirmed + newer).isNotEmpty() && folderExists()
        val synced = if (!exists) emptyList() else newer.filter { note ->
            try {
                isInDrive(note)
            } catch (e: DriveException) {
                if (!e.onlyThisFile) throw e
                false
            }
        }
        // The user may have read the question for a long time. A text must not leave the phone if Drive has lost it since.
        val confirmed = if (skipCheck) plan.confirmed else plan.confirmed.filter { note ->
            try {
                exists && isInDrive(note)
            } catch (e: DriveException) {
                if (!e.onlyThisFile) throw e
                false
            }
        }
        // Again after the files: the folder may have gone to the trash since the first look.
        val inDrive = if (skipCheck || (confirmed + synced).isEmpty() || folderExists()) confirmed + synced else emptyList()
        val leaving = (inDrive + if (keepOthers) emptyList() else plan.others).associateBy { it.id }
        notes.read {
            for (note in notes()) {
                if (skipCheck && note.pending is Pending.Update) {
                    log(notes.event(Event.Kind.HISTORY_UNAVAILABLE, note.name))
                }
                when {
                    note.deleted -> removeNote(note.id)   // its text is already in the app trash
                    note.isAsIn(leaving[note.id]) -> {
                        with(notes) { keep(note, Saved.Kind.FOLDER_CHANGED) }
                        removeNote(note.id)
                    }
                    else -> put(note.copy(link = null, pending = null, mark = note.mark.withoutDriveState()))
                }
            }
            this.folderId = folderId
        }
    }

    private fun Note.isAsIn(other: Note?) = other != null && text == other.text && link?.fileId == other.link?.fileId

    private fun stopped(reason: SyncResult.Reason, message: String? = null) = SyncResult.Stopped(reason, message)

    private companion object {
        /** A pass that meets a change made in the meantime leaves it to the next pass. */
        const val MAX_PASSES = 3
    }
}

internal class CancelledException : Exception()

internal class FolderUnavailableException : Exception()

/** Removes marks that describe the Drive file. Marks about conflicts and recovered texts stay. */
internal fun Mark?.withoutDriveState(): Mark? = when (this) {
    Mark.NOT_IN_DRIVE, Mark.REMOVAL_ASKED, Mark.REMOVAL_APPROVED -> null
    else -> this
}
