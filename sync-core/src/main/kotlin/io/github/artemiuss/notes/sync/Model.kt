package io.github.artemiuss.notes.sync

/** MD5 of a text in lower-case hex, the same value Drive reports. It identifies a text everywhere. */
public typealias TextHash = String

/**
 * A note on the phone. Its text is stored separately under [text].
 *
 * A note without a [link] is not in Drive yet. A [deleted] note is hidden from the user; the row stays only until the
 * deletion has reached Drive.
 */
public data class Note(
    val id: String,
    val name: String,
    val text: TextHash,
    /**
     * Shown to the user. Not used in decisions, except that a deleted note with an unfinished upload has the time of the deletion
     * here, for the end of the wait. See [SyncPass].
     */
    val editedAt: Long,
    val link: Link? = null,
    val pending: Pending? = null,
    val deleted: Boolean = false,
    val mark: Mark? = null,
    /** What the user has not seen yet about the text, while [mark] says something about the Drive file. */
    val unseen: Mark? = null,
)

/** The Drive file of a note and the version on which the phone and Drive last agreed. */
public data class Link(val fileId: String, val base: Base)

public data class Base(val name: String, val text: TextHash, val revisionId: String?)

/** A request that was, or is about to be, sent to Drive and whose result has not been recorded. */
public sealed interface Pending {
    /** The file is created with an ID chosen in advance, so a retry cannot create a second one. */
    public data class Create(val fileId: String, val name: String, val sent: List<TextHash>) : Pending

    /**
     * [knownRevisions] existed before the upload. Any other revision that we did not send is a foreign edit.
     * [refusals] counts how often Drive refused to return such an edit.
     */
    public data class Update(
        val sent: List<TextHash>,
        val knownRevisions: Set<String>,
        val refusals: Int = 0,
    ) : Pending

    public data object Trash : Pending

    /** Without it, our own [name] would look like one that somebody gave the file in Drive, if the answer is lost. */
    public data class Rename(val name: String) : Pending
}

/** What became of a deletion that the user asked for. */
public sealed interface Deletion {
    /** The note is in the app trash, under [savedId]. */
    public data class Done(val savedId: String) : Deletion

    /** There is no such note any more. */
    public data object Gone : Deletion

    /** The note is not the one that the user has seen, so it stays. */
    public data object Changed : Deletion
}

/** Something the user should look at or decide. */
public enum class Mark {
    /** The original note of a conflict: it now has the Drive version. */
    CONFLICT_DRIVE,

    /** The copy that keeps the phone version of a conflict. */
    CONFLICT_PHONE,

    /**
     * A foreign edit that our upload overwrote, saved from the revision history. If there were several, the original
     * note gets this mark and the texts are kept as [Saved.Kind.OVERWRITTEN].
     */
    RECOVERED,

    /**
     * The file is unavailable: permanently deleted, or access was lost. The user decides. On a deleted note it means that only
     * the phone was to forget it: should the file come back, it is not touched.
     */
    NOT_IN_DRIVE,

    /** Many notes disappeared from the Drive folder at once. The user decides. */
    REMOVAL_ASKED,

    /** The user agreed to a removal that needed a question. */
    REMOVAL_APPROVED,
    ;

    /** Whether it describes the Drive file. The others are about the text and stay until the user has looked at it. */
    public val isAboutFile: Boolean get() = this == NOT_IN_DRIVE || this == REMOVAL_ASKED || this == REMOVAL_APPROVED
}

/** Says something about the Drive file. A mark about the text comes back with [withoutFileMark]. */
internal fun Note.withFileMark(new: Mark): Note = copy(mark = new, unseen = if (mark?.isAboutFile == false) mark else unseen)

internal fun Note.withoutFileMark(): Note = if (mark?.isAboutFile == true) copy(mark = unseen, unseen = null) else this

/**
 * Says something about the text, without hiding a question about the file. [Mark.RECOVERED] stays when a conflict comes: only
 * this mark points to overwritten versions, while the copy of a conflict has a mark of its own.
 */
internal fun Note.withTextMark(new: Mark): Note = when {
    new == Mark.CONFLICT_DRIVE && (mark == Mark.RECOVERED || unseen == Mark.RECOVERED) -> this
    mark?.isAboutFile == true -> copy(unseen = new)
    else -> copy(mark = new)
}

/** A text that the user can get back: a deleted note, or a text that sync replaced. */
public data class Saved(
    val id: String,
    val kind: Kind,
    val noteId: String,
    val name: String,
    val text: TextHash,
    /** Only shown to the user. */
    val savedAt: Long,
    /** How long the entry has been kept, counted by [Notes.cleanUp], so that a wrong clock cannot expire it early. */
    val age: Long = 0,
    /** When [age] was last counted. */
    val agedAt: Long = savedAt,
) {
    public enum class Kind { DELETED_ON_PHONE, REMOVED_IN_DRIVE, FOLDER_CHANGED, PREVIOUS_VERSION, OVERWRITTEN, DISCARDED }
}

/** An entry of the activity log. Contains no note text. */
public data class Event(val at: Long, val kind: Kind, val noteName: String? = null, val detail: String? = null) {
    public enum class Kind {
        UPLOADED, DOWNLOADED, CREATED_IN_DRIVE, TRASHED_IN_DRIVE, REMOVED_FROM_PHONE, DELETION_CANCELLED, CONFLICT,
        RECOVERED, RENAMED, NAME_REPLACED, NOT_IN_DRIVE, HISTORY_UNAVAILABLE, FAILED,
    }
}
