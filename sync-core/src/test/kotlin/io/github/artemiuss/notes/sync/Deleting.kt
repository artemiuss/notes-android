package io.github.artemiuss.notes.sync

/** Deletes the note as it is now. The app has to say which text the user has seen; see [Notes.delete]. */
fun Notes.delete(noteId: String): Deletion {
    val seen = list().find { it.id == noteId }?.text ?: return Deletion.Gone
    return delete(noteId, seen)
}
