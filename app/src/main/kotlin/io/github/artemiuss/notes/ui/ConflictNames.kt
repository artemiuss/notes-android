package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Note

// Nothing in the database links the two notes of a conflict. What stays, also after "Got it" and on other phones, is
// the name of the copy, which sync-core makes from the name of the original.

/** What the name of a conflict copy says. [device] is the one whose text the copy has. */
internal data class ConflictName(val original: String, val device: String)

/**
 * Reads `Name (conflict, Pixel 8, 2026-12-29 14-03).md`, also with the number of a name that was taken. The part that
 * was added last counts, so the copy of a copy belongs to that copy. A device name can have commas and brackets.
 */
internal fun conflictName(name: String): ConflictName? {
    val (added, extension) = END.find(name)?.destructured ?: return null
    val stem = name.dropLast(added.length + extension.length)
    val start = stem.lastIndexOf(BEGINNING)
    if (start < 0) return null
    return ConflictName(stem.take(start) + extension, stem.substring(start + BEGINNING.length))
}

private const val BEGINNING = " (conflict, "
private val END = Regex("""(, \d{4}-\d\d-\d\d \d\d-\d\d\)(?: \(\d+\))?)(\.md|\.txt)$""", RegexOption.IGNORE_CASE)

/** By the names only. Upper and lower case are the same, as everywhere in the app. */
internal fun Note.isConflictCopyOf(original: Note): Boolean =
    id != original.id && conflictName(name)?.original.equals(original.name, ignoreCase = true)

/**
 * The notes that [note] had a conflict with: the original of a copy and the copies of an original. Empty if the other
 * note was renamed or is not there any more. Several notes in Drive can have the same name, and then all of them are
 * here, because the names do not tell which one it was.
 */
internal fun conflictPartners(notes: List<Note>, note: Note): List<Note> {
    val original = conflictName(note.name)?.original
    return notes.filter { it.id != note.id && (it.name.equals(original, ignoreCase = true) || it.isConflictCopyOf(note)) }
}
