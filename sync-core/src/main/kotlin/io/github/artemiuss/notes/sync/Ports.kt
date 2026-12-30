package io.github.artemiuss.notes.sync

/**
 * Durable storage of texts by hash. Texts are never changed in place, so a crash can leave an unused text behind but
 * never a damaged one.
 */
public interface TextStore {
    /**
     * Returns only after the text is safely on disk. Replaces an existing text with this hash, which may be damaged.
     * Throws [java.io.IOException] if the text cannot be stored.
     */
    public fun put(hash: TextHash, bytes: ByteArray)

    public fun get(hash: TextHash): ByteArray?

    /** The stored texts, without unfinished files. */
    public fun hashes(): Set<TextHash>

    public fun remove(hash: TextHash)
}

/** The database. Everything done in one [transaction] is kept or lost as a whole. */
public interface Database {
    /** Runs [block] alone. If it throws, nothing is changed. */
    public fun <T> transaction(block: Tx.() -> T): T
}

public interface Tx {
    /** The Drive folder being synced, or null if none is selected. */
    public var folderId: String?

    public fun notes(): List<Note>

    public fun note(id: String): Note?

    /** Adds the note or replaces the one with the same ID. */
    public fun put(note: Note)

    public fun removeNote(id: String)

    public fun saved(): List<Saved>

    public fun put(saved: Saved)

    public fun removeSaved(id: String)

    public fun log(event: Event)
}

/** A file or folder in Drive. */
public data class RemoteFile(
    val id: String,
    val name: String,
    /** Null for folders, shortcuts and Google Docs, which are not synced. */
    val text: TextHash?,
    val revisionId: String?,
    val parents: Set<String>,
    /** Also true when only a parent folder was trashed. */
    val trashed: Boolean = false,
    val explicitlyTrashed: Boolean = false,
    /** Only shown to the user. Never used in decisions. */
    val modifiedAt: Long? = null,
)

public data class RemoteRevision(val id: String, val text: TextHash?)

/**
 * The requests sync needs from Drive. There is deliberately no permanent deletion.
 *
 * Every method throws [DriveException] when the result is unknown or the request was refused. After an exception, a
 * change may or may not have been made. An implementation must not repeat a change whose outcome is unknown: a repeated
 * upload could overwrite an edit made in between.
 */
public interface Drive {
    /** The file or folder, trashed or not, or null if Drive answers 404. */
    public fun get(fileId: String): RemoteFile?

    /** All files in the folder that are not trashed. Throws if the listing is incomplete. */
    public fun list(folderId: String): List<RemoteFile>

    public fun newFileId(): String

    /** Returns null if a file with this ID already exists (409). */
    public fun create(folderId: String, fileId: String, name: String, bytes: ByteArray): RemoteFile?

    /** [name] is the current name. Without it, Drive could take a `.txt` file for something else. */
    public fun update(fileId: String, name: String, bytes: ByteArray): RemoteFile

    public fun rename(fileId: String, name: String): RemoteFile

    public fun setTrashed(fileId: String, trashed: Boolean): RemoteFile

    /** The current text. */
    public fun download(fileId: String): ByteArray

    /** All revisions Drive still has, in no particular order. Throws if the list is incomplete. */
    public fun revisions(fileId: String): List<RemoteRevision>

    public fun downloadRevision(fileId: String, revisionId: String): ByteArray
}

/** [onlyThisFile] means the request was refused for this file, and others may still succeed. */
public class DriveException(
    message: String,
    public val onlyThisFile: Boolean = false,
    public val signInNeeded: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Things that differ between the app and the tests. */
public interface Environment {
    /** Only for display and for counting how long deleted notes have been kept. */
    public fun now(): Long

    public fun newId(): String

    /** Time as it appears in the name of a copy, for example `2026-12-29 14-03`. */
    public fun timeForName(): String

    public val deviceName: String
}
