package io.github.artemiuss.notes.sync

/** Changes nothing at all. It cannot lose anything either, so only the comparison at the end may catch it. */
class IdleEngine(private val notes: Notes) : Syncer {
    override fun run(isCancelled: () -> Boolean): SyncResult = SyncResult.Finished(failed = 0)

    override fun planFolderChange() = FolderChange(emptyList(), notes.list())

    override fun changeFolder(plan: FolderChange, folderId: String?, keepOthers: Boolean): FolderChange? = notes.read {
        val others = plan.others.map { it.id }.toSet()
        if (notes().any { it.id !in others }) return@read FolderChange(emptyList(), notes())
        this.folderId = folderId
        for (note in notes()) {
            if (keepOthers) {
                put(note.copy(link = null, pending = null))
            } else {
                with(notes) { keep(note, Saved.Kind.FOLDER_CHANGED) }
                removeNote(note.id)
            }
        }
        null
    }
}

/**
 * Sync as one might write it in an evening: the last writer wins. It exists only to prove that [Simulation] notices
 * what is wrong with it: it never checks before an upload, keeps no previous versions, believes that a file missing from
 * the list was deleted, forgets about renaming and does not record what it is about to create.
 */
class LastWriterWins(
    private val notes: Notes,
    private val drive: Drive,
    private val flaw: Flaw? = null,
) : Syncer {
    enum class Flaw { UPLOADS_UNCHANGED_NOTES, COPIES_NOTES, TOUCHES_OTHER_FILES, THROWS }

    override fun run(isCancelled: () -> Boolean): SyncResult {
        val folderId = notes.read { folderId } ?: return SyncResult.Stopped(SyncResult.Reason.NO_FOLDER)
        return try {
            sync(folderId)
            SyncResult.Finished(failed = 0)
        } catch (e: DriveException) {
            if (flaw == Flaw.THROWS) throw e
            SyncResult.Stopped(SyncResult.Reason.DRIVE_ERROR, e.message)
        }
    }

    private fun sync(folderId: String) {
        val listed = drive.list(folderId)
        val files = listed.filter { it.text != null && isNoteName(it.name) }.associateBy { it.id }
        if (flaw == Flaw.TOUCHES_OTHER_FILES) listed.filter { it.id !in files }.forEach { drive.rename(it.id, "other") }
        val known = notes.read { notes() }
        for (note in known) {
            val link = note.link
            val file = files[link?.fileId]
            when {
                note.deleted -> {
                    if (file != null) drive.setTrashed(file.id, true)
                    notes.read { removeNote(note.id) }
                }
                link == null -> create(folderId, note)
                file == null -> notes.read { removeNote(note.id) }
                note.text != link.base.text || flaw == Flaw.UPLOADS_UNCHANGED_NOTES -> {
                    agree(note, drive.update(file.id, file.name, notes.bytes(note.text)))
                }
                file.text != link.base.text -> {
                    val bytes = drive.download(file.id)
                    notes.commit(bytes) { text -> put(note.copy(text = text, link = Link(file.id, Base(file.name, text, null)))) }
                }
            }
        }
        for (file in files.values.filter { file -> known.none { it.link?.fileId == file.id } }) {
            val bytes = drive.download(file.id)
            notes.commit(bytes) { text ->
                val note = with(notes) { newNote(file.name, text) }
                put(note.copy(link = Link(file.id, Base(file.name, text, null))))
            }
        }
        if (flaw == Flaw.COPIES_NOTES) {
            notes.read { notes().firstOrNull()?.let { put(it.copy(id = notes.environment.newId(), link = null)) } }
        }
    }

    private fun create(folderId: String, note: Note) {
        val file = drive.create(folderId, drive.newFileId(), note.name, notes.bytes(note.text)) ?: return
        agree(note, file)
    }

    private fun agree(note: Note, file: RemoteFile) = notes.read {
        note(note.id)?.let { put(it.copy(link = Link(file.id, Base(file.name, note.text, file.revisionId)))) }
    }

    override fun planFolderChange() = FolderChange(emptyList(), notes.list())

    override fun changeFolder(plan: FolderChange, folderId: String?, keepOthers: Boolean): FolderChange? = notes.read {
        this.folderId = folderId
        notes().forEach { put(it.copy(link = null, pending = null)) }
        null
    }
}
