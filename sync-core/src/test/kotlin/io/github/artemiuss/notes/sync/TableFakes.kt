package io.github.artemiuss.notes.sync

import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

internal const val TABLE_FOLDER = "folder"
internal const val TABLE_ELSEWHERE = "elsewhere"
internal const val TABLE_CONFLICT = "(conflict, Pixel 8, 2026-12-29 14-03)"
internal const val TABLE_RECOVERED = "(recovered, 2026-12-29 14-03)"

/** Computed here, not with the function under test. */
internal fun tableHash(text: String): TextHash =
    MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

internal fun tableLostConnection() = DriveException("The connection was lost")

internal fun tableRefused() = DriveException("Refused for this file", onlyThisFile = true)

internal class TableTexts : TextStore {
    val stored = LinkedHashMap<TextHash, ByteArray>()

    override fun put(hash: TextHash, bytes: ByteArray) {
        stored[hash] = bytes.copyOf()
    }

    override fun get(hash: TextHash): ByteArray? = stored[hash]?.copyOf()

    override fun hashes(): Set<TextHash> = stored.keys.toSet()

    override fun remove(hash: TextHash) {
        stored.remove(hash)
    }
}

internal class TableDatabase : Database {
    private var folder: String? = TABLE_FOLDER
    private var notes = LinkedHashMap<String, Note>()
    private var saved = LinkedHashMap<String, Saved>()
    var events = ArrayList<Event>()
        private set

    private val tx = object : Tx {
        override var folderId: String?
            get() = folder
            set(value) {
                folder = value
            }

        override fun notes() = notes.values.toList()
        override fun note(id: String) = notes[id]
        override fun put(note: Note) {
            require(note.unseen == null || (note.mark?.isAboutFile == true && !note.unseen.isAboutFile)) { "The database would refuse $note" }
            notes[note.id] = note
        }

        override fun removeNote(id: String) {
            notes.remove(id)
        }

        override fun saved() = saved.values.toList()
        override fun put(saved: Saved) {
            this@TableDatabase.saved[saved.id] = saved
        }

        override fun removeSaved(id: String) {
            saved.remove(id)
        }

        override fun log(event: Event) {
            events.add(event)
        }
    }

    @Synchronized
    override fun <T> transaction(block: Tx.() -> T): T {
        val before = listOf(folder, LinkedHashMap(notes), LinkedHashMap(saved), ArrayList(events))
        try {
            return tx.block()
        } catch (e: Throwable) {
            @Suppress("UNCHECKED_CAST")
            run {
                folder = before[0] as String?
                notes = before[1] as LinkedHashMap<String, Note>
                saved = before[2] as LinkedHashMap<String, Saved>
                events = before[3] as ArrayList<Event>
            }
            throw e
        }
    }
}

internal class TableEnvironment : Environment {
    var time = 1_800_000_000_000L
    var nameTime = "2026-12-29 14-03"
    private var lastId = 0

    override fun now() = time
    override fun newId() = "id-${++lastId}"
    override fun timeForName() = nameTime
    override val deviceName = "Pixel 8"
}

internal enum class TableCall {
    GET, LIST, CREATE, UPDATE, RENAME, TRASH, UNTRASH, DOWNLOAD, REVISIONS, DOWNLOAD_REVISION
}

/** Behaves as experiment E2 in the specification describes the real Drive. */
internal class TableDrive : Drive {
    class Revision(val id: String, val text: String)

    class File(val id: String, var name: String, var parent: String, var isText: Boolean = true) {
        val revisions = ArrayList<Revision>()
        var trashed = false
        val text get() = revisions.last().text
    }

    private class Hook(
        val call: TableCall,
        val target: String?,
        val after: Boolean,
        var skip: Int,
        val always: Boolean,
        val action: () -> Unit,
    ) {
        var fired = 0
    }

    val files = LinkedHashMap<String, File>()
    val writes = ArrayList<String>()
    val calls = ArrayList<TableCall>()

    /** Folder ID to "is in the trash". A missing folder was permanently deleted. */
    val folders = linkedMapOf(TABLE_FOLDER to false, TABLE_ELSEWHERE to false)

    /** The folder is in the trash only because its own parent was trashed. */
    var folderParentTrashed = false
    var damageDownloads = false

    private val hooks = ArrayList<Hook>()
    private var lastFile = 0
    private var lastNewId = 0
    private var lastRevision = 0

    // --- what people do in Drive or on the computer ------------------------------------------------------------------

    fun add(name: String, text: String, folder: String = TABLE_FOLDER, id: String = "file-${++lastFile}"): String {
        files[id] = File(id, name, folder)
        edit(id, text)
        return id
    }

    fun addOther(name: String): String =
        add(name, "").also { files.getValue(it).isText = false }

    /** Every text that was ever in Drive, to show a hash as text. */
    val everyText = HashMap<TextHash, String>()

    fun edit(id: String, text: String) {
        everyText[tableHash(text)] = text
        files.getValue(id).revisions.add(Revision("revision-${++lastRevision}", text))
    }

    fun trash(id: String) {
        files.getValue(id).trashed = true
    }

    fun move(id: String, folder: String = TABLE_ELSEWHERE) {
        files.getValue(id).parent = folder
    }

    fun deleteForever(id: String) {
        files.remove(id)
    }

    fun deleteFolderForever(folder: String = TABLE_FOLDER) {
        folders.remove(folder)
        files.values.removeAll { it.parent == folder }
    }

    // --- things that happen in the middle of a request ---------------------------------------------------------------

    /** Runs [action] when the request arrives, before it has any effect. Throwing means that it never arrived. */
    fun before(call: TableCall, target: String? = null, skip: Int = 0, always: Boolean = false, action: () -> Unit) {
        hooks.add(Hook(call, target, after = false, skip, always, action))
    }

    /** Runs [action] after the request took effect. Throwing means that the response was lost. */
    fun after(call: TableCall, target: String? = null, skip: Int = 0, always: Boolean = false, action: () -> Unit) {
        hooks.add(Hook(call, target, after = true, skip, always, action))
    }

    fun clearHooks() {
        checkHooks()
        hooks.clear()
    }

    /** A test whose planned failure never happened would prove nothing. */
    fun checkHooks() = hooks.forEach {
        assertTrue(it.fired > 0, "The planned event at ${it.call} ${it.target ?: ""} did not happen")
    }

    private fun fire(call: TableCall, target: String?, after: Boolean) {
        val due = hooks.filter {
            it.call == call && it.after == after && (it.target == null || it.target == target) &&
                (it.always || it.fired == 0)
        }
        for (hook in due) if (hook.skip > 0) hook.skip-- else {
            hook.fired++
            hook.action()
        }
    }

    private fun <T> request(call: TableCall, target: String?, block: () -> T): T {
        calls.add(call)
        fire(call, target, after = false)
        return block().also { fire(call, target, after = true) }
    }

    // --- requests ----------------------------------------------------------------------------------------------------

    private fun isFolderTrashed(folder: String) =
        folders[folder] == true || (folder == TABLE_FOLDER && folderParentTrashed)

    private fun remote(file: File) = RemoteFile(
        id = file.id,
        name = file.name,
        text = if (file.isText) tableHash(file.text) else null,
        revisionId = if (file.isText) file.revisions.last().id else null,
        parents = setOf(file.parent),
        trashed = file.trashed || isFolderTrashed(file.parent),
        explicitlyTrashed = file.trashed,
    )

    private fun known(id: String) = files[id] ?: throw DriveException("404", onlyThisFile = true)

    override fun get(fileId: String): RemoteFile? = request(TableCall.GET, fileId) {
        if (fileId in folders) {
            RemoteFile(
                fileId, fileId, null, null, setOf("root"),
                trashed = isFolderTrashed(fileId), explicitlyTrashed = folders[fileId] == true,
            )
        } else files[fileId]?.let(::remote)
    }

    override fun list(folderId: String): List<RemoteFile> = request(TableCall.LIST, folderId) {
        files.values.filter { it.parent == folderId }.map(::remote).filter { !it.trashed }
    }

    override fun newFileId(): String = "new-${++lastNewId}"

    override fun create(folderId: String, fileId: String, name: String, bytes: ByteArray): RemoteFile? =
        request(TableCall.CREATE, fileId) {
            if (fileId in files) null
            else {
                if (folderId !in folders) throw DriveException("The folder does not exist")
                add(name, String(bytes), folderId, fileId)
                writes.add("create ${tableId(fileId)}")
                remote(known(fileId))
            }
        }

    override fun update(fileId: String, name: String, bytes: ByteArray): RemoteFile = request(TableCall.UPDATE, fileId) {
        known(fileId)
        edit(fileId, String(bytes))
        writes.add("update ${tableId(fileId)}")
        remote(known(fileId))
    }

    override fun rename(fileId: String, name: String): RemoteFile = request(TableCall.RENAME, fileId) {
        known(fileId).name = name
        writes.add("rename ${tableId(fileId)}")
        remote(known(fileId))
    }

    override fun setTrashed(fileId: String, trashed: Boolean): RemoteFile =
        request(if (trashed) TableCall.TRASH else TableCall.UNTRASH, fileId) {
            known(fileId).trashed = trashed
            writes.add("${if (trashed) "trash" else "untrash"} ${tableId(fileId)}")
            remote(known(fileId))
        }

    override fun download(fileId: String): ByteArray = request(TableCall.DOWNLOAD, fileId) {
        val text = known(fileId).text
        (if (damageDownloads) text.dropLast(1) else text).toByteArray()
    }

    /** Newest first except for the oldest one, because the order is not reliable. */
    override fun revisions(fileId: String): List<RemoteRevision> = request(TableCall.REVISIONS, fileId) {
        val all = known(fileId).revisions.map { RemoteRevision(it.id, tableHash(it.text)) }
        all.take(1) + all.drop(1).reversed()
    }

    override fun downloadRevision(fileId: String, revisionId: String): ByteArray =
        request(TableCall.DOWNLOAD_REVISION, fileId) {
            val revision = known(fileId).revisions.find { it.id == revisionId }
            revision?.text?.toByteArray() ?: throw DriveException("404", onlyThisFile = true)
        }
}

/** IDs chosen by the app are not part of the expected result, so they are all shown as `new`. */
private fun tableId(id: String) = if (id.startsWith("new-") || id.startsWith("id-")) "new" else id

/**
 * One phone and one Drive. Tests put the starting state in place directly, so that each test depends only on the rule
 * it checks. The whole state is compared as text:
 *
 * - a note: `note-1 A.md = text -> file-1 (base A.md = text) PENDING deleted MARK`, with the base only if it differs;
 * - a saved entry: `KIND A.md = text`;
 * - a Drive file: `file-1 A.md = text`, then `trashed` or the folder if it is not the synced one.
 */
internal class TableWorld {
    val drive = TableDrive()
    val texts = TableTexts()
    val database = TableDatabase()
    val environment = TableEnvironment()
    val notes = Notes(database, texts, environment)
    val engine = SyncEngine(notes, drive)
    private var lastNote = 0

    // --- starting state ----------------------------------------------------------------------------------------------

    fun store(text: String): TextHash = tableHash(text).also { texts.put(it, text.toByteArray()) }

    /** A note that is not in Drive, or one with an unfinished [pending] creation. */
    fun newNote(name: String, text: String, pending: Pending? = null, mark: Mark? = null): String {
        val id = "note-${++lastNote}"
        val note = Note(id, name, store(text), environment.time, pending = pending, mark = mark)
        database.transaction { put(note) }
        return id
    }

    /** A note and its file, `note-N` and `file-N`, equal on both sides. */
    fun synced(name: String, text: String): String {
        val fileId = drive.add(name, text)
        val id = newNote(name, text)
        val base = Base(name, tableHash(text), drive.files.getValue(fileId).revisions.last().id)
        change(id) { it.copy(link = Link(fileId, base)) }
        return id
    }

    fun change(noteId: String, change: (Note) -> Note) = database.transaction { put(change(note(noteId)!!)) }

    /** The user edited the note; nothing has been sent yet. */
    fun edit(noteId: String, text: String) = store(text).let { hash -> change(noteId) { it.copy(text = hash) } }

    fun rename(noteId: String, name: String) = change(noteId) { it.copy(name = name) }

    // --- reading -----------------------------------------------------------------------------------------------------

    fun note(id: String): Note = assertNotNull(database.transaction { note(id) }, "$id does not exist")

    fun noteNamed(name: String): Note = notes.list().single { it.name == name }

    fun savedTexts(): Set<String> = notes.saved().map { "${it.name} = ${show(it.text)}" }.toSet()

    fun events(kind: Event.Kind): List<Event> = database.events.filter { it.kind == kind }

    private fun show(hash: TextHash): String = texts.stored[hash]?.let { String(it) }
        ?: drive.everyText[hash]?.let { "$it (not stored)" }
        ?: "unknown text"

    private fun showBase(hash: TextHash) = show(hash).removeSuffix(" (not stored)")

    private fun show(note: Note) = buildString {
        append("${tableId(note.id)} ${note.name} = ${show(note.text)}")
        note.link?.let { link ->
            append(" -> ${tableId(link.fileId)}")
            if (link.base.name != note.name || link.base.text != note.text) {
                append(" (base ${link.base.name} = ${showBase(link.base.text)})")
            }
            val file = drive.files[link.fileId]
            if (file != null && file.revisions.none { it.id == link.base.revisionId && tableHash(it.text) == link.base.text }) {
                append(" (base revision ${link.base.revisionId} does not have the base text)")
            }
        }
        note.pending?.let { append(" PENDING ${it::class.simpleName}") }
        if (note.deleted) append(" deleted")
        note.mark?.let { append(" $it") }
    }

    private fun show(file: TableDrive.File) = buildString {
        append("${tableId(file.id)} ${file.name} = ${file.text}")
        if (file.parent != TABLE_FOLDER) append(" in ${file.parent}")
        if (file.trashed) append(" trashed")
    }

    fun noteLines() = database.transaction { notes() }.map(::show).sorted()
    fun savedLines() = notes.saved().map { "${it.kind} ${it.name} = ${show(it.text)}" }.sorted()
    fun driveLines() = drive.files.values.map(::show).sorted()

    fun state(): String = describe(noteLines(), savedLines(), driveLines(), drive.writes)

    private fun describe(notes: List<String>, saved: List<String>, drive: List<String>, writes: List<String>) =
        listOf("Notes" to notes, "Saved" to saved, "Drive" to drive, "Drive writes: ${writes.size}" to writes)
            .joinToString("\n") { (title, lines) -> (listOf(title) + lines.sorted().map { "  $it" }).joinToString("\n") }

    // --- running and checking ----------------------------------------------------------------------------------------

    /** One run that must reach the end without refused files. */
    fun sync() = assertEquals<SyncResult>(SyncResult.Finished(0), engine.run())

    /** For results that the specification does not tie to one run: runs until nothing changes. */
    fun settle() {
        repeat(6) {
            val before = state()
            sync()
            if (state() == before) return
        }
        fail("Still changing after 6 runs:\n${state()}")
    }

    /** Compares everything. [saved] is null where the specification leaves the kind of an entry open. */
    fun expect(
        notes: List<String> = emptyList(),
        saved: List<String>? = emptyList(),
        drive: List<String> = emptyList(),
        writes: List<String> = emptyList(),
    ) {
        this.drive.checkHooks()
        assertEquals(describe(notes, saved ?: savedLines(), drive, writes), state())
        val linked = database.transaction { notes() }.mapNotNull { it.link?.fileId }
        assertEquals(linked.distinct(), linked, "Two notes have the same file")
    }

    /** [expect], and one more run neither changes nor writes anything. */
    fun expectSettled(
        notes: List<String> = emptyList(),
        saved: List<String>? = emptyList(),
        drive: List<String> = emptyList(),
        writes: List<String> = emptyList(),
    ) {
        expect(notes, saved, drive, writes)
        val before = state()
        sync()
        assertEquals(before, state(), "A repeated run must change nothing")
    }

    /** The run stopped for [reason] and left everything as it was. */
    fun expectStoppedWithoutChanges(reason: SyncResult.Reason) {
        val before = state()
        val result = engine.run()
        drive.checkHooks()
        assertEquals(reason, (result as? SyncResult.Stopped)?.reason, "Result: $result")
        assertEquals(before, state(), "A stopped run must change nothing")
    }
}
