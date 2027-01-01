package io.github.artemiuss.notes.sync

import kotlin.random.Random

enum class Op(val writes: Boolean = false) {
    GET, LIST, NEW_ID, CREATE(true), UPDATE(true), RENAME(true), TRASH(true), DOWNLOAD, REVISIONS, DOWNLOAD_REVISION,
}

/** [fileId] is the folder for [Op.LIST] and null for [Op.NEW_ID]. */
data class Request(val op: Op, val fileId: String?)

enum class Fault {
    /** The request never reached Drive. */
    LOST_REQUEST,

    /** Drive did what was asked, but the client does not know it. */
    LOST_RESPONSE,

    /** Drive refused the request for this file only. */
    REFUSED,
    SIGN_IN_NEEDED,
}

/**
 * Google Drive in memory, as experiment E2 found it. Several [Client]s can use it.
 *
 * The public functions that change files are for the people who work in Drive directly: in the web UI or through a
 * computer. Nothing here is thread-safe: a simulation is single-threaded, so that a seed always gives the same run.
 */
class FakeDrive(
    /** Decides the order of listings and revisions. Replaceable, so that each step can have its own order. */
    var random: Random = Random(0),
    /** Only this many of the newest revisions of a file are kept. */
    var historyLimit: Int = Int.MAX_VALUE,
) {
    class Revision(val id: String, val bytes: ByteArray, val author: String, val savedAt: Int) {
        val text: TextHash = textHash(bytes)

        /** Drive lists the revision but refuses to download it. */
        var unreadable = false
    }

    /** Where a file was until [until]. */
    private class Place(val until: Int, val parent: String, val explicitlyTrashed: Boolean)

    class Item(val id: String, var name: String, parent: String, val isFolder: Boolean) {
        var parent = parent
            internal set
        var explicitlyTrashed = false
            internal set
        val revisions = mutableListOf<Revision>()

        /** Every text the file has ever had, also after its revisions were purged. */
        val allTexts = mutableSetOf<TextHash>()
        private val earlier = mutableListOf<Place>()

        /** Null for folders and Google Docs. */
        val head: Revision? get() = revisions.lastOrNull()

        internal fun place(now: Int, parent: String = this.parent, trashed: Boolean = explicitlyTrashed) {
            earlier += Place(now, this.parent, explicitlyTrashed)
            this.parent = parent
            explicitlyTrashed = trashed
        }

        /** Was the file itself trashed, or outside [folderId], at any moment since [since]? */
        fun wasRemovedFrom(folderId: String?, since: Int): Boolean =
            explicitlyTrashed || parent != folderId ||
                earlier.any { it.until >= since && (it.explicitlyTrashed || it.parent != folderId) }
    }

    private val items = LinkedHashMap<String, Item>()

    /** Files that exist, but to which the account of the phones has no access now. Requests give 404. */
    val withoutAccess = mutableSetOf<String>()
    private val deleted = HashMap<String, Item>()
    private var lastId = 0

    /** Counts everything that happens, so that events can be ordered without a clock. */
    var tick = 0
        private set

    /** Called when an upload of [Client] replaces the current text of a file. */
    var onOverwrite: (client: Client, item: Item, replaced: Revision, sent: TextHash) -> Unit = { _, _, _, _ -> }

    /** Called when an old revision can no longer be downloaded: purged, unreadable, or deleted with its file. */
    var onRevisionLost: (item: Item, revision: Revision) -> Unit = { _, _ -> }

    /** Called before a client changes something. [item] is null for a new file. */
    var onWrite: (client: Client, request: Request, folderId: String?, item: Item?) -> Unit = { _, _, _, _ -> }

    fun nextTick(): Int = ++tick

    // --- looking at Drive from outside -----------------------------------------------------------------------------

    fun item(id: String): Item? = items[id]

    /** The item even if it was permanently deleted. */
    fun itemEver(id: String): Item? = items[id] ?: deleted[id]

    fun all(): Collection<Item> = items.values

    fun isTrashed(item: Item): Boolean =
        generateSequence(item) { items[it.parent] }.any { it.explicitlyTrashed }

    /** The files in the folder that are notes and are not trashed. */
    fun notesIn(folderId: String): List<Item> = items.values.filter {
        it.parent == folderId && it.head != null && isNoteName(it.name) && !isTrashed(it)
    }

    fun text(id: String): String = items.getValue(id).head!!.bytes.decodeToString()

    // --- people who use Drive directly -----------------------------------------------------------------------------

    fun addFolder(name: String, parent: String = ROOT): String = add(name, parent, isFolder = true).id

    /** A Google Doc or a shortcut: a file without a text of its own. */
    fun addGoogleDoc(parent: String, name: String): String = add(name, parent, isFolder = false).id

    fun addFile(parent: String, name: String, text: String, by: String = "web"): String =
        add(name, parent, isFolder = false).also { addRevision(it, text.encodeToByteArray(), by) }.id

    fun save(id: String, text: String, by: String = "web") = addRevision(items.getValue(id), text.encodeToByteArray(), by)

    fun rename(id: String, name: String) {
        nextTick()
        items.getValue(id).name = name
    }

    fun trash(id: String) = items.getValue(id).place(nextTick(), trashed = true)

    fun untrash(id: String) = items.getValue(id).place(nextTick(), trashed = false)

    fun move(id: String, folderId: String) = items.getValue(id).place(nextTick(), parent = folderId)

    /** Afterwards the ID gives 404. A folder takes everything in it along. */
    fun deletePermanently(id: String) {
        nextTick()
        items.values.filter { it.parent == id }.map { it.id }.forEach(::deletePermanently)
        val item = items.remove(id) ?: return
        deleted[id] = item
        item.revisions.forEach { onRevisionLost(item, it) }
    }

    /** Drive removes all old revisions of a file whenever it wants to. The current text stays. */
    fun purgeHistory(id: String) = keepNewest(items.getValue(id), 1)

    fun makeOldRevisionsUnreadable(id: String) {
        val item = items.getValue(id)
        item.revisions.dropLast(1).filter { !it.unreadable }.forEach {
            it.unreadable = true
            onRevisionLost(item, it)
        }
    }

    private fun newId(prefix: String) = "$prefix${++lastId}"

    private fun add(name: String, parent: String, isFolder: Boolean, id: String = newId("F")): Item {
        nextTick()
        return Item(id, name, parent, isFolder).also { items[id] = it }
    }

    private fun addRevision(item: Item, bytes: ByteArray, by: String): Revision {
        val revision = Revision(newId("r"), bytes.copyOf(), by, nextTick())
        item.revisions += revision
        item.allTexts += revision.text
        keepNewest(item, historyLimit)
        return revision
    }

    private fun keepNewest(item: Item, count: Int) {
        while (item.revisions.size > count) onRevisionLost(item, item.revisions.removeFirst())
    }

    private fun Item.toRemote() = RemoteFile(
        id, name, head?.text, head?.id, setOf(parent), trashed = isTrashed(this), explicitlyTrashed = explicitlyTrashed,
    )

    // --- the app ---------------------------------------------------------------------------------------------------

    /** Drive as one device sees it, with its own failures and its own counters. */
    inner class Client(val name: String) : Drive {
        /** Runs before each request, so another device can act in every gap between a check and a change. */
        var beforeRequest: (Request) -> Unit = {}
        var fault: (Request) -> Fault? = { null }

        /** Runs the effect of each writing request. A test can stop the app before or after it. */
        var aroundWrite: (Request, effect: () -> Unit) -> Unit = { _, effect -> effect() }

        var requests = 0
            private set

        /** Attempts to change something, whether or not they succeeded. */
        var writes = 0
            private set

        override fun get(fileId: String): RemoteFile? = request(Op.GET, fileId) { items[fileId]?.takeIf { it.id !in withoutAccess }?.toRemote() }

        /** A trashed folder gives an empty list and not an error. This is why sync checks the folder twice. */
        override fun list(folderId: String): List<RemoteFile> = request(Op.LIST, folderId) {
            findFolder(folderId)
            items.values.filter { it.parent == folderId && !isTrashed(it) && it.id !in withoutAccess }.map { it.toRemote() }.shuffled(random)
        }

        override fun newFileId(): String = request(Op.NEW_ID, null) { newId("F") }

        /** A trashed folder still accepts files. They are then trashed together with it. */
        override fun create(folderId: String, fileId: String, name: String, bytes: ByteArray): RemoteFile? =
            request(Op.CREATE, fileId, folderId) {
                findFolder(folderId)
                if (fileId in items) null
                else add(name, folderId, isFolder = false, fileId).also { addRevision(it, bytes, this.name) }.toRemote()
            }

        /** Drive does not notice that the text changed since the client last looked, and accepts trashed files. */
        override fun update(fileId: String, name: String, bytes: ByteArray): RemoteFile = request(Op.UPDATE, fileId) {
            val item = find(fileId)
            val replaced = item.head ?: throw DriveException("$fileId has no text", onlyThisFile = true)
            onOverwrite(this, item, replaced, textHash(bytes))
            addRevision(item, bytes, name)
            item.toRemote()
        }

        override fun rename(fileId: String, name: String): RemoteFile = request(Op.RENAME, fileId) {
            find(fileId).also { this@FakeDrive.rename(fileId, name) }.toRemote()
        }

        override fun setTrashed(fileId: String, trashed: Boolean): RemoteFile = request(Op.TRASH, fileId) {
            find(fileId).also { it.place(nextTick(), trashed = trashed) }.toRemote()
        }

        override fun download(fileId: String): ByteArray = request(Op.DOWNLOAD, fileId) {
            (find(fileId).head ?: throw DriveException("$fileId has no text", onlyThisFile = true)).bytes.copyOf()
        }

        override fun revisions(fileId: String): List<RemoteRevision> = request(Op.REVISIONS, fileId) {
            find(fileId).revisions.map { RemoteRevision(it.id, it.text) }.shuffled(random)
        }

        override fun downloadRevision(fileId: String, revisionId: String): ByteArray =
            request(Op.DOWNLOAD_REVISION, fileId) {
                val revision = find(fileId).revisions.firstOrNull { it.id == revisionId && !it.unreadable }
                    ?: throw DriveException("Revision $revisionId is not available", onlyThisFile = true)
                revision.bytes.copyOf()
            }

        private fun find(id: String): Item = items[id]?.takeIf { id !in withoutAccess } ?: throw DriveException("404: $id", onlyThisFile = true)

        /** Without the folder nothing works, so this is not a problem of one file. */
        private fun findFolder(id: String): Item = items[id] ?: throw DriveException("404: folder $id")

        private fun <T> request(op: Op, fileId: String?, folderId: String? = null, effect: () -> T): T {
            val request = Request(op, fileId)
            beforeRequest(request)
            requests++
            if (op.writes) writes++
            val fault = fault(request)
            when (fault) {
                Fault.LOST_REQUEST -> throw DriveException("No connection")
                Fault.REFUSED -> throw DriveException("403: $fileId", onlyThisFile = true)
                Fault.SIGN_IN_NEEDED -> throw DriveException("401", signInNeeded = true)
                Fault.LOST_RESPONSE, null -> {}
            }
            var result: Result<T>? = null
            if (op.writes) {
                onWrite(this, request, folderId, fileId?.let { items[it] })
                aroundWrite(request) { result = runDrive(effect) }
            } else {
                result = runDrive(effect)
            }
            if (fault == Fault.LOST_RESPONSE) throw DriveException("Connection lost")
            return result!!.getOrThrow()
        }

        /** Only an answer of Drive is a result. Anything else, such as a failed check of a test, goes straight up. */
        private fun <T> runDrive(effect: () -> T): Result<T> = try {
            Result.success(effect())
        } catch (e: DriveException) {
            Result.failure(e)
        }
    }

    companion object {
        const val ROOT = "root"
    }
}
