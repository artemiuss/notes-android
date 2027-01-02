package io.github.artemiuss.notes.sync

/** Where the Drive file of a note is. */
private sealed interface Remote {
    data class Present(val file: RemoteFile) : Remote

    data class Trashed(val file: RemoteFile) : Remote

    data class Moved(val file: RemoteFile) : Remote

    /** 404: permanently deleted, or access was lost. */
    data object Unavailable : Remote
}

/**
 * One pass over the folder.
 *
 * Every change to a note is made in a transaction that first checks that the note is still the one the decision was
 * made for. If it is not, or if the file changed in the meantime, nothing is done and [again] asks for another pass. What
 * the last pass has [unfinished] is reported as a failure.
 */
internal class SyncPass(
    private val notes: Notes,
    private val drive: Drive,
    private val folderId: String,
    private val isCancelled: () -> Boolean = { false },
    removedBefore: Int = 0,
    private val reported: Set<Pair<String, String?>> = emptySet(),
) {
    /** Names and problems of what failed. What is in [reported] is not logged again. */
    val failures = mutableSetOf<Pair<String, String?>>()

    var again = false
        private set

    /** Names of what this pass has left to the next one, with the reason. */
    val unfinished = LinkedHashMap<String, String>()
    var failed = 0
        private set

    /** Notes removed from the phone without a question, in this pass and the earlier passes of the run. */
    var removed = removedBefore
        private set

    /** Problems that may concern more than one file, such as a lost connection. */
    private var problems = 0
    private var lastProblem: DriveException? = null

    private val remote = HashMap<String, Remote>()

    /** Names of all files in the folder by file ID. */
    private val fileNames = HashMap<String, String>()

    /** Files in the folder that no note is linked to. */
    private val newFiles = LinkedHashMap<String, RemoteFile>()

    fun run() {
        readFolder()
        each({ it.isWaiting() && it.link?.fileId.let { id -> remote[id] ?: Remote.Unavailable } == Remote.Unavailable }) {
            if (notes.environment.now() - it.editedAt >= Notes.KEEP) forget(it)
        }
        each({ it.pending != null && !(it.isWaiting() && it.link?.fileId !in remote) }) { settle(it) }
        unfinished.clear()   // this pass goes on with these notes as they are now
        linkReplacedFiles()
        val removable = askAboutRemovals()
        // An unfinished request cannot be settled while the file is unavailable, but the user must be asked.
        each({ it.link != null && (it.pending == null || remote[it.link.fileId] == Remote.Unavailable) }) {
            syncLinked(it, removable)
        }
        linkSameFiles()
        for (file in newFiles.values) guarded(file.name) { downloadNew(file) }
        each({ it.link == null && !it.deleted && (it.pending == null || it.trackedFileId() in remote) }) { create(it) }
        lastProblem?.let { throw it }
    }

    /** After the last pass: what is unfinished has failed. */
    fun giveUp() {
        val names = failures.map { it.first }.toSet()
        unfinished.filterKeys { it !in names }.forEach { (name, reason) -> failed(name, reason) }
    }

    /** Checks the unfinished uploads and deletions without syncing, before the link to their files is given up. */
    fun finishRequests() {
        val done = HashSet<String>()
        while (true) {
            // Read again each time: the user may have deleted or restored a note while it was being checked.
            val note = notes.read { notes() }
                .firstOrNull { (it.pending is Pending.Update || it.pending == Pending.Trash) && it.id !in done } ?: return
            if (note.pending is Pending.Update) {
                val file = try {
                    settleUpdate(note, note.pending)
                } catch (e: DriveException) {
                    // The user does not see this note any more and could do nothing about a refusal.
                    if (!e.onlyThisFile || !note.isWaiting()) throw e
                    null
                }
                if (file == null) {
                    done += note.id
                    notes.read { log(Event.Kind.HISTORY_UNAVAILABLE, note.name) }
                }
            } else {
                done += note.id
                finishTrash(note)
            }
        }
    }

    /** Like [settleTrash], which needs to know where all files are. */
    private fun finishTrash(note: Note) {
        val link = note.link ?: return
        try {
            val file = drive.get(link.fileId)
            if (file?.explicitlyTrashed == true && !file.isAsDeleted(link)) drive.setTrashed(file.id, false)
        } catch (e: DriveException) {
            // Refused for good, maybe because the file is somebody else's now. That must not hold up the change.
            if (!e.onlyThisFile) throw e
            notes.read { log(Event.Kind.FAILED, note.name, e.message) }
        }
        change(note) { put(it.copy(pending = null)) }
    }

    /** Whether the file in the trash is the one that the user has deleted, and not one with a later edit or moved away. */
    private fun RemoteFile.isAsDeleted(link: Link) = text == link.base.text && folderId in parents

    // --- reading Drive -------------------------------------------------------------------------------------------

    private fun readFolder() {
        checkFolder()
        val listed = drive.list(folderId).associateBy { it.id }
        val trackedNotes = notes.read { notes() }.filter { it.trackedFileId() != null }
        val tracked = trackedNotes.mapNotNull { it.trackedFileId() }.toSet()
        val found = HashMap<String, RemoteFile?>()
        for (note in trackedNotes) {
            val id = note.trackedFileId()!!
            try {
                found[id] = listed[id] ?: drive.get(id)
            } catch (e: DriveException) {
                // Nothing is known about this file, so nothing is done with its note in this pass.
                if (!e.onlyThisFile) throw e
                if (!note.isWaiting()) failed(note.name, e.message)
            }
        }
        checkFolder()
        found.forEach { (id, file) -> remote[id] = stateOf(file) }
        listed.values.forEach { fileNames[it.id] = it.name }
        listed.values.filter { it.id !in tracked && it.text != null && isNoteName(it.name) }
            .forEach { newFiles[it.id] = it }
    }

    private fun checkFolder() {
        if (drive.get(folderId)?.trashed != false) throw FolderUnavailableException()
    }

    private fun Note.trackedFileId(): String? = link?.fileId ?: (pending as? Pending.Create)?.fileId

    private fun stateOf(file: RemoteFile?): Remote = when {
        file == null -> Remote.Unavailable
        file.explicitlyTrashed -> Remote.Trashed(file)
        folderId !in file.parents -> Remote.Moved(file)
        file.trashed -> throw FolderUnavailableException()   // trashed together with the folder
        else -> Remote.Present(file)
    }

    /** The file as it is right now, if it still has the text the decision was based on. */
    private fun unchanged(note: Note): RemoteFile? {
        val link = note.link!!
        val state = refresh(link.fileId)
        val file = (state as? Remote.Present)?.file?.takeIf { it.text == link.base.text }
        if (file == null) later(note.name)
        return file
    }

    private fun later(name: String, reason: String = "Changed while it was being synced") {
        again = true
        unfinished[name] = reason
    }

    private fun refresh(fileId: String): Remote = stateOf(drive.get(fileId)).also { remote[fileId] = it }

    // --- unfinished requests -------------------------------------------------------------------------------------

    private fun settle(note: Note) {
        when (val pending = note.pending) {
            is Pending.Create -> settleCreate(note, pending)
            is Pending.Update -> settleUpdate(note, pending)?.let { remote[it.id] = stateOf(it) }
            Pending.Trash -> settleTrash(note)
            is Pending.Rename -> settleRename(note, pending)
            null -> Unit
        }
    }

    /** If the file exists, the note is linked to it, with the text we sent as the base. */
    private fun settleCreate(note: Note, pending: Pending.Create) {
        val file = when (val state = remote[pending.fileId] ?: return) {
            Remote.Unavailable -> {
                // Not created yet. [create] tries again with the same ID.
                if (note.deleted) change(note) { removeNote(it.id) }
                return
            }
            is Remote.Present -> state.file
            is Remote.Trashed -> state.file
            is Remote.Moved -> state.file
        }
        val ours = file.text.takeIf { it in pending.sent }
        change(note) {
            // With another text in the file, nobody knows which of our requests arrived before it. As the base, the text
            // of the note would make it look unchanged, and it would be replaced without a conflict copy.
            val sent = ours ?: pending.sent.lastOrNull { text -> text != it.text } ?: pending.sent.last()
            val base = Base(pending.name, sent, file.revisionId.takeIf { ours != null })
            put(it.copy(link = Link(pending.fileId, base), pending = null))
        }
    }

    /**
     * Finds out whether an upload arrived and whether it overwrote a foreign edit. This runs after every upload, so
     * a lost response is not a special case. Returns the file as it is now, or null if it is unavailable.
     */
    private fun settleUpdate(note: Note, pending: Pending.Update): RemoteFile? {
        val link = note.link ?: return null
        if (drive.get(link.fileId) == null) return null
        var refused = false
        val listed = try {
            drive.revisions(link.fileId)
        } catch (e: DriveException) {
            if (!e.onlyThisFile) throw e
            refused = true
            emptyList()
        }
        // Asked for after the revisions: an edit that is still the current text was not overwritten.
        val head = drive.get(link.fileId) ?: return null
        val added = listed.filter { it.id !in pending.knownRevisions }
        val arrived = head.text?.takeIf { it in pending.sent && head.revisionId !in pending.knownRevisions }
            ?: pending.sent.lastOrNull { sent -> added.any { it.text == sent } }
        // Certain only if the history is complete.
        val neverArrived = arrived == null && !refused && added.none { it.text == null } &&
            listed.map { it.id }.containsAll(pending.knownRevisions)

        val overwritten = HashMap<TextHash, ByteArray>()
        // The same text is in the file again, so the note gets it with the next download. But the file may change before that.
        val inFile = HashMap<TextHash, ByteArray>()
        for (revision in if (neverArrived) emptyList() else added) {
            if (revision.id == head.revisionId || revision.text in pending.sent) continue
            try {
                val bytes = drive.downloadRevision(link.fileId, revision.id)
                val text = textHash(bytes)
                if (revision.text != null && revision.text != text) refused = true
                else if (text !in pending.sent) (if (text == head.text) inFile else overwritten)[text] = bytes
            } catch (e: DriveException) {
                if (!e.onlyThisFile) throw e
                if (revision.text == null || revision.text != head.text) refused = true
            }
        }
        if (refused && pending.refusals < MAX_REFUSALS) {
            change(note) { put(it.copy(pending = pending.copy(refusals = pending.refusals + 1))) }
            throw DriveException("Drive refused to return an overwritten version", onlyThisFile = true)
        }

        // If the file left the folder, the edit that landed on it must still count as unsent. Otherwise the note
        // would look unchanged and would follow the file out of the phone.
        val inFolder = folderId in head.parents && !head.explicitlyTrashed
        val base = if (arrived == null || !inFolder) link.base
        else Base(link.base.name, arrived, head.revisionId.takeIf { head.text == arrived })
        if (head.text != base.text) later(note.name)

        notes.commit(overwritten + inFile) {
            val current = expect(note) ?: return@commit
            // What the user can get back for this note. The same text in another note is no help: it may change or go at any time.
            val known = saved().filter { it.noteId == current.id }.map { it.text } + current.text + link.base.text +
                notes().filter { (it.mark == Mark.RECOVERED || it.unseen == Mark.RECOVERED) && !it.deleted }.map { it.text }
            val recovered = overwritten.keys - known.toSet()
            // One text is the edit our upload overwrote. Several can only appear after a lost response, and then most
            // of them are later saves that Drive keeps in no reliable order. A note for each would flood the folder.
            val several = recovered.size > 1 && !current.deleted
            val marked = if (several) current.withTextMark(Mark.RECOVERED) else current
            put(marked.copy(link = link.copy(base = base), pending = null))
            for (text in inFile.keys - known.toSet()) with(notes) { keep(current.copy(text = text), Saved.Kind.OVERWRITTEN) }
            if (arrived != null) log(Event.Kind.UPLOADED, current.name)
            if (refused) log(Event.Kind.HISTORY_UNAVAILABLE, current.name)
            if (recovered.isNotEmpty()) log(Event.Kind.RECOVERED, current.name)
            var owner = current
            if (!several && recovered.isNotEmpty()) {
                val name = nameWith(current.name, "recovered", notes.environment.timeForName())
                owner = with(notes) { newNote(uniqueName(name, visibleNames()), recovered.first(), Mark.RECOVERED) }
            }
            // A deleted note cannot show them, so they belong to the new one.
            for (text in if (several) recovered else recovered.drop(1)) {
                with(notes) { keep(owner.copy(text = text), Saved.Kind.OVERWRITTEN) }
            }
        }
        return head
    }

    private fun settleTrash(note: Note) {
        val link = note.link ?: return
        when (val state = remote[link.fileId] ?: return) {
            is Remote.Trashed ->
                if (state.file.isAsDeleted(link)) forget(note) else undoTrash(note)
            is Remote.Present -> change(note) { put(it.copy(pending = null)) }
            is Remote.Moved, Remote.Unavailable -> forget(note)
        }
    }

    private fun settleRename(note: Note, pending: Pending.Rename) {
        val link = note.link ?: return
        fun name(state: Remote) = when (state) {
            Remote.Unavailable -> null
            is Remote.Present -> state.file.name
            is Remote.Trashed -> state.file.name
            is Remote.Moved -> state.file.name
        }
        // The list may be a little behind, so the file itself is asked before our name is believed not to have arrived.
        var name = name(remote[link.fileId] ?: return)
        if (name != null && name != pending.name) name = name(refresh(link.fileId))
        if (name == null) return
        val base = if (name == pending.name) link.base.copy(name = name) else link.base
        change(note) { put(it.copy(link = link.copy(base = base), pending = null)) }
    }

    /** The file was edited or moved just before we trashed it. An edit beats a deletion, and a moved file is not ours. */
    private fun undoTrash(note: Note) {
        val fileId = note.link!!.fileId
        remote[fileId] = stateOf(drive.setTrashed(fileId, false))
        change(note) { put(it.copy(pending = null)) }
    }

    // --- decisions -----------------------------------------------------------------------------------------------

    /** Some editors save by deleting the file and creating a new one with the same name. */
    private fun linkReplacedFiles() {
        val linked = notes.read { notes() }.filter { it.link != null && it.pending == null }
        for ((name, sameName) in linked.groupBy { it.link!!.base.name }) {
            // A deleted note must not take over the new file: it would trash it.
            val note = sameName.singleOrNull()?.takeIf { !it.deleted } ?: continue
            if (remote[note.link!!.fileId] !is Remote.Trashed) continue
            val file = newFiles.values.filter { it.name == name }.singleOrNull() ?: continue
            change(note) {
                val base = note.link.base
                val revisionId = file.revisionId.takeIf { file.text == base.text }
                put(it.copy(link = Link(file.id, base.copy(revisionId = revisionId))))
                newFiles.remove(file.id)
                remote[file.id] = Remote.Present(file)
            }
        }
    }

    /** Returns the notes that may be removed from the phone because their files left the folder. */
    private fun askAboutRemovals(): Set<String> = notes.read {
        val removals = notes().filter { note ->
            val state = note.link?.let { remote[it.fileId] }
            !note.deleted && note.pending == null && note.text == note.link?.base?.text &&
                (state is Remote.Trashed || state is Remote.Moved)
        }
        val (approved, others) = removals.partition { it.mark == Mark.REMOVAL_APPROVED }
        val ask = removed + others.size >= ASK_FROM || others.any { it.mark == Mark.REMOVAL_ASKED }
        if (ask) others.filter { it.mark != Mark.REMOVAL_ASKED }.forEach { put(it.withFileMark(Mark.REMOVAL_ASKED)) }
        (if (ask) approved else removals).map { it.id }.toSet()
    }

    private fun syncLinked(note: Note, removable: Set<String>) {
        val base = note.link!!.base
        when (val state = remote[note.link.fileId] ?: return) {
            Remote.Unavailable -> when {
                // From now on, only the phone is to forget it: nobody expects a file to go to the trash weeks later.
                note.deleted && note.pending is Pending.Update ->
                    if (!note.isWaiting()) change(note) { put(it.copy(mark = Mark.NOT_IN_DRIVE)) }
                note.deleted -> forget(note)
                note.mark != Mark.NOT_IN_DRIVE -> change(note) {
                    put(it.withFileMark(Mark.NOT_IN_DRIVE))
                    log(Event.Kind.NOT_IN_DRIVE, it.name)
                }
            }
            is Remote.Trashed, is Remote.Moved -> when {
                note.deleted -> forget(note)
                // Changed text stays. Without a link, the note is created in the folder again.
                note.text != base.text -> change(note) {
                    put(it.withoutFileMark().copy(link = null))
                }
                note.id in removable -> removeFromPhone(note)
            }
            is Remote.Present -> {
                if (note.deleted && note.mark == Mark.NOT_IN_DRIVE) {
                    forget(note)
                    if (state.file.text != null && isNoteName(state.file.name)) newFiles[state.file.id] = state.file
                    return
                }
                if (note.deleted) {
                    if (state.file.text == base.text) trash(note) else replaceText(note, state.file)
                    return
                }
                var refusal: DriveException? = null
                val named = try {
                    syncName(note, state.file)
                } catch (e: DriveException) {
                    // The text can still be synced under the old name.
                    if (!e.onlyThisFile) throw e
                    refusal = e
                    notes.read { expect(note) }
                } ?: return
                syncText(named, (remote[note.link.fileId] as? Remote.Present)?.file ?: return)
                refusal?.let { throw it }
            }
        }
    }

    /** Returns the note with its name in order, or null if something changed in the meantime. */
    private fun syncName(note: Note, file: RemoteFile): Note? {
        val link = note.link!!
        if (file.name != link.base.name) {
            return change(note) {
                if (it.name != link.base.name && it.name != file.name) log(Event.Kind.NAME_REPLACED, file.name, it.name)
                put(it.withoutFileMark().copy(name = file.name, link = link.copy(base = link.base.copy(name = file.name))))
            }
        }
        if (note.name != link.base.name) {
            val now = refresh(link.fileId)
            if (now !is Remote.Present || now.file.name != link.base.name) {
                later(note.name)
                return null
            }
            // The name was free on the phone, but may have been taken in Drive since.
            val sending = change(note) {
                val name = freeName(it, link.fileId)
                put(it.copy(name = name, pending = Pending.Rename(name)))
            } ?: return null
            val renamed = try {
                drive.rename(link.fileId, sending.name)
            } catch (e: DriveException) {
                if (e.onlyThisFile) change(sending) { put(it.copy(pending = null)) }   // refused, so the file has its old name
                throw e
            }
            remote[link.fileId] = stateOf(renamed)
            fileNames[link.fileId] = renamed.name
            return change(sending) {
                put(it.withoutFileMark().copy(pending = null, link = link.copy(base = link.base.copy(name = renamed.name))))
                log(Event.Kind.RENAMED, renamed.name)
            }
        }
        return if (note.mark?.isAboutFile == true) change(note) { put(it.withoutFileMark()) } else note
    }

    private fun syncText(note: Note, file: RemoteFile) {
        val base = note.link!!.base
        when {
            file.text == null -> throw DriveException("The file has no text", onlyThisFile = true)
            note.text == file.text -> {
                if (base.text != file.text) change(note) {
                    put(it.copy(link = note.link.copy(base = Base(base.name, file.text, file.revisionId))))
                }
                if (note.text in notes.damaged) download(file)?.let { bytes -> notes.commit(bytes) {} }
            }
            note.text == base.text -> replaceText(note, file)
            file.text == base.text -> upload(note)
            else -> conflict(note, file)
        }
    }

    // --- actions on a linked note --------------------------------------------------------------------------------

    private fun upload(note: Note) {
        val link = note.link!!
        val known = drive.revisions(link.fileId).map { it.id }
        // Asked for after the revisions: whatever appears after this moment is not in the list and will be noticed.
        val file = unchanged(note) ?: return
        val pending = Pending.Update(listOf(note.text), (known + listOfNotNull(file.revisionId)).toSet())
        val bytes = notes.bytes(note.text)
        val sending = change(note) { put(it.copy(pending = pending)) } ?: return
        drive.update(link.fileId, file.name, bytes)
        settleUpdate(sending, pending)?.let { remote[it.id] = stateOf(it) }
    }

    /** Takes the Drive text. The replaced text is kept, because the new one may have started from an older version. */
    private fun replaceText(note: Note, file: RemoteFile) {
        val bytes = download(file) ?: return
        notes.commit(bytes) { text ->
            val current = expect(note, sameText = true) ?: return@commit
            val kind = if (current.deleted) Saved.Kind.DELETED_ON_PHONE else Saved.Kind.PREVIOUS_VERSION
            // The text of a deleted note is normally in the app trash already.
            val kept = current.deleted && saved().any { it.noteId == current.id && it.text == current.text }
            if (!kept) with(notes) { keep(current, kind) }
            put(current.withDriveText(text, file).copy(deleted = false))
            log(if (current.deleted) Event.Kind.DELETION_CANCELLED else Event.Kind.DOWNLOADED, current.name)
            if (current.deleted) later(current.name)   // the name may differ as well
        }
    }

    private fun conflict(note: Note, file: RemoteFile) {
        val bytes = download(file) ?: return
        notes.commit(bytes) { text ->
            val current = expect(note, sameText = true) ?: return@commit
            with(notes) { newNote(conflictName(current.name), current.text, Mark.CONFLICT_PHONE, current.editedAt) }
            put(current.withDriveText(text, file).withTextMark(Mark.CONFLICT_DRIVE))
            log(Event.Kind.CONFLICT, current.name)
        }
    }

    private fun Note.withDriveText(text: TextHash, file: RemoteFile) = copy(
        text = text,
        editedAt = file.modifiedAt ?: notes.environment.now(),
        link = link!!.copy(base = Base(link.base.name, text, file.revisionId)),
    )

    private fun trash(note: Note) {
        val link = note.link!!
        unchanged(note) ?: return
        val sending = change(note) { put(it.copy(pending = Pending.Trash)) } ?: return
        val file = drive.setTrashed(link.fileId, true)
        if (file.text != link.base.text || folderId !in file.parents) {
            undoTrash(sending)
            later(note.name)
        } else {
            fileNames.remove(link.fileId)
            change(sending) {
                removeNote(it.id)
                log(Event.Kind.TRASHED_IN_DRIVE, it.name)
            }
        }
    }

    private fun removeFromPhone(note: Note) {
        val state = refresh(note.link!!.fileId)
        if (state !is Remote.Trashed && state !is Remote.Moved) {
            later(note.name)
            return
        }
        notes.read {
            val current = expect(note, sameText = true) ?: return@read
            with(notes) { keep(current, Saved.Kind.REMOVED_IN_DRIVE) }
            removeNote(current.id)
            if (current.mark != Mark.REMOVAL_APPROVED) removed++
            log(Event.Kind.REMOVED_FROM_PHONE, current.name)
        }
    }

    /** A file without access may come back, and then an edit that our upload has overwritten can still be saved. */
    private fun Note.isWaiting() = deleted && pending is Pending.Update && mark == Mark.NOT_IN_DRIVE

    /** Drops a deleted note whose file is gone as well. Its text is in the app trash. */
    private fun forget(note: Note) {
        change(note) {
            if (it.pending is Pending.Update) log(Event.Kind.HISTORY_UNAVAILABLE, it.name)
            removeNote(it.id)
        }
    }

    // --- notes and files without a counterpart -------------------------------------------------------------------

    private fun linkSameFiles() {
        for (note in notes.read { notes() }.filter { it.link == null && it.pending == null && !it.deleted }) {
            val file = newFiles.values.firstOrNull { it.name == note.name && it.text == note.text } ?: continue
            change(note) {
                if (it.text != file.text) return@change
                put(it.copy(link = Link(file.id, Base(file.name, file.text, file.revisionId))))
                newFiles.remove(file.id)
            }
        }
    }

    private fun downloadNew(file: RemoteFile) {
        val bytes = download(file) ?: return
        notes.commit(bytes) { text ->
            if (notes().any { it.trackedFileId() == file.id }) return@commit
            val editedAt = file.modifiedAt ?: notes.environment.now()
            val note = with(notes) { newNote(file.name, text, editedAt = editedAt) }
            put(note.copy(link = Link(file.id, Base(file.name, text, file.revisionId))))
            log(Event.Kind.DOWNLOADED, file.name)
        }
    }

    private fun create(note: Note) {
        val earlier = note.pending as? Pending.Create
        val fileId = earlier?.fileId ?: drive.newFileId()
        val bytes = notes.bytes(note.text)
        val sending = change(note) { current ->
            val name = freeName(current, fileId)
            val sent = earlier?.sent.orEmpty() - note.text + note.text
            put(current.copy(name = name, pending = Pending.Create(fileId, name, sent)))
        } ?: return
        val file = drive.create(folderId, fileId, sending.name, bytes)
        if (file == null) {
            // The ID is taken: an earlier request did arrive. If the file is gone again, a new ID is needed.
            later(note.name)
            if (refresh(fileId) == Remote.Unavailable) change(sending) { put(it.copy(pending = null)) }
            else settle(sending)
            return
        }
        fileNames[fileId] = file.name
        change(sending) {
            put(it.copy(link = Link(fileId, Base(file.name, file.text ?: note.text, file.revisionId)), pending = null))
            log(Event.Kind.CREATED_IN_DRIVE, it.name)
        }
    }

    /** The name of the note, with a number if another note or file has it. */
    private fun Tx.freeName(note: Note, fileId: String): String {
        val others = notes().filter { it.id != note.id && !it.deleted }.map { it.name }
        return uniqueName(note.name, others + fileNames.filterKeys { it != fileId }.values)
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    /** The current text of the file, or null if it is no longer the one we expect. */
    private fun download(file: RemoteFile): ByteArray? =
        drive.download(file.id).takeIf { textHash(it) == file.text }
            .also { if (it == null) later(file.name, "The downloaded text is not the one in Drive") }

    /**
     * The note as it is now, if sync may still act on it. The user can edit or rename it at any time, which does not
     * matter unless [sameText] is needed. Deleting or restoring it always does.
     */
    private fun Tx.expect(note: Note, sameText: Boolean = false): Note? {
        val current = note(note.id)?.takeIf {
            it.link == note.link && it.pending == note.pending && it.deleted == note.deleted &&
                (!sameText || it.text == note.text)
        }
        if (current == null) later(note.name)
        return current
    }

    /** Runs [block] on the current note and returns the result, or null if the note changed in the meantime. */
    private fun change(note: Note, block: Tx.(Note) -> Unit): Note? = notes.read {
        val current = expect(note) ?: return@read null
        block(current)
        note(note.id)
    }

    private fun Tx.log(kind: Event.Kind, name: String, detail: String? = null) =
        log(notes.event(kind, name, detail))

    private fun each(which: (Note) -> Boolean, action: (Note) -> Unit) {
        for (id in notes.read { notes() }.filter(which).map { it.id }) {
            val note = notes.read { note(id) }?.takeIf(which) ?: continue
            guarded(note.name) { action(note) }
        }
    }

    /**
     * A problem with one note must not keep the others from being synced. A request that times out may also mean that
     * there is no connection, so after a few of those the run stops.
     */
    private fun guarded(name: String, action: () -> Unit) {
        if (isCancelled()) throw CancelledException()
        val problem = try {
            action()
            return
        } catch (e: DriveException) {
            if (e.signInNeeded) throw e
            if (!e.onlyThisFile) {
                lastProblem = e
                if (++problems >= MAX_PROBLEMS) throw e
            }
            e.message
        } catch (e: DamagedTextException) {
            e.message
        }
        failed(name, problem)
    }

    private fun failed(name: String, problem: String?) {
        failed++
        if (failures.add(name to problem) && name to problem !in reported) notes.read { log(Event.Kind.FAILED, name, problem) }
    }

    private companion object {
        /** From this many notes on, the app asks before removing them from the phone. */
        const val ASK_FROM = 5

        /** After this many refusals an overwritten version is given up, so that the note can sync again. */
        const val MAX_REFUSALS = 5

        const val MAX_PROBLEMS = 3
    }
}
