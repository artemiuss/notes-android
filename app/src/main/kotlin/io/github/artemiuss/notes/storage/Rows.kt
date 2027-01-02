package io.github.artemiuss.notes.storage

import androidx.room.Entity
import androidx.room.PrimaryKey
import io.github.artemiuss.notes.sync.Base
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Link
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Pending
import io.github.artemiuss.notes.sync.Saved
import java.io.IOException
import kotlin.enums.enumEntries
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** The database contains something this version of the app did not write. Nothing is guessed or skipped. */
class DamagedDatabaseException(message: String) : IOException(message)

/** One row holds the whole note, so a single query always sees a consistent one. */
@Entity(tableName = "notes")
internal data class NoteRow(
    @PrimaryKey val id: String,
    val name: String,
    val text: String,
    val editedAt: Long,
    val deleted: Boolean,
    val mark: String?,
    val fileId: String?,
    val baseName: String?,
    val baseText: String?,
    val baseRevisionId: String?,
    val pending: String?,
    val pendingFileId: String?,
    val pendingName: String?,
    /** A JSON array, like [pendingKnownRevisions]. */
    val pendingSent: String?,
    val pendingKnownRevisions: String?,
    val pendingRefusals: Int?,
    /** Since version 2. */
    val unseen: String?,
)

@Entity(tableName = "saved")
internal data class SavedRow(
    @PrimaryKey val id: String,
    val kind: String,
    val noteId: String,
    val name: String,
    val text: String,
    val savedAt: Long,
    val age: Long,
    val agedAt: Long,
)

@Entity(tableName = "events")
internal data class EventRow(
    /** The order of the log. The time is not used for it, because the clock can be wrong. */
    @PrimaryKey(autoGenerate = true) val number: Long,
    val at: Long,
    val kind: String,
    val noteName: String?,
    val detail: String?,
)

/** The selected folder. There is one row at most. */
@Entity(tableName = "folder")
internal data class FolderRow(@PrimaryKey val slot: Int, val folderId: String)

/** Kept apart from the selected folder, so that a name can be stored before its folder is selected. */
@Entity(tableName = "folder_names")
internal data class FolderNameRow(@PrimaryKey val folderId: String, val name: String)

private const val CREATE = "CREATE"
private const val UPDATE = "UPDATE"
private const val TRASH = "TRASH"
private const val RENAME = "RENAME"

internal fun Note.toRow(): NoteRow {
    val create = pending as? Pending.Create
    val update = pending as? Pending.Update
    val rename = pending as? Pending.Rename
    return NoteRow(
        id = id,
        name = name,
        text = text,
        editedAt = editedAt,
        deleted = deleted,
        mark = mark?.name,
        fileId = link?.fileId,
        baseName = link?.base?.name,
        baseText = link?.base?.text,
        baseRevisionId = link?.base?.revisionId,
        pending = when (pending) {
            null -> null
            is Pending.Create -> CREATE
            is Pending.Update -> UPDATE
            Pending.Trash -> TRASH
            is Pending.Rename -> RENAME
        },
        pendingFileId = create?.fileId,
        pendingName = create?.name ?: rename?.name,
        pendingSent = (create?.sent ?: update?.sent)?.toJson(),
        pendingKnownRevisions = update?.knownRevisions?.toJson(),
        pendingRefusals = update?.refusals,
        unseen = unseen?.name,
    )
}

internal fun NoteRow.toNote(): Note {
    val shown = mark?.let { enumValue<Mark>(it, "mark") }
    val hidden = unseen?.let { enumValue<Mark>(it, "unseen") }
    expect(hidden == null || (!hidden.isAboutFile && shown?.isAboutFile == true), "unseen")
    return Note(id, name, text, editedAt, link(), pending(), deleted, shown, hidden)
}

private fun NoteRow.link(): Link? {
    if (fileId == null) {
        expect(baseName == null && baseText == null && baseRevisionId == null, "link")
        return null
    }
    return Link(fileId, Base(baseName.required("link"), baseText.required("link"), baseRevisionId))
}

private fun NoteRow.pending(): Pending? {
    val result = when (pending) {
        null -> null
        CREATE -> Pending.Create(
            pendingFileId.required("pending"),
            pendingName.required("pending"),
            pendingSent.required("pending").fromJson(),
        )
        UPDATE -> Pending.Update(
            pendingSent.required("pending").fromJson(),
            pendingKnownRevisions.required("pending").fromJson().toSet(),
            pendingRefusals.required("pending"),
        )
        TRASH -> Pending.Trash
        RENAME -> Pending.Rename(pendingName.required("pending"))
        else -> damaged("pending")
    }
    expect(result is Pending.Create || pendingFileId == null, "pending")
    expect(result is Pending.Create || result is Pending.Rename || pendingName == null, "pending")
    expect(result is Pending.Update || (pendingKnownRevisions == null && pendingRefusals == null), "pending")
    expect(result is Pending.Create || result is Pending.Update || pendingSent == null, "pending")
    return result
}

internal fun Saved.toRow() = SavedRow(id, kind.name, noteId, name, text, savedAt, age, agedAt)

internal fun SavedRow.toSaved() = Saved(id, enumValue(kind, "kind"), noteId, name, text, savedAt, age, agedAt)

internal fun Event.toRow() = EventRow(number = 0, at, kind.name, noteName, detail)

internal fun EventRow.toEvent() = Event(at, enumValue(kind, "kind"), noteName, detail)

private val STRINGS = ListSerializer(String.serializer())

private fun Collection<String>.toJson(): String = Json.encodeToString(STRINGS, toList())

private fun String.fromJson(): List<String> = try {
    Json.decodeFromString(STRINGS, this)
} catch (_: SerializationException) {
    damaged("pending")   // the message of the parser would quote the content
}

private inline fun <reified T : Enum<T>> enumValue(name: String, column: String): T =
    enumEntries<T>().firstOrNull { it.name == name } ?: damaged(column)

private fun <T : Any> T?.required(column: String): T = this ?: damaged(column)

private fun expect(condition: Boolean, column: String) {
    if (!condition) damaged(column)
}

private fun damaged(column: String): Nothing =
    throw DamagedDatabaseException("The database has an unknown value in \"$column\"")
