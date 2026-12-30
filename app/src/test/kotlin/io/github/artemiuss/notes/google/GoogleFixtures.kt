package io.github.artemiuss.notes.google

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.artemiuss.notes.sync.Database
import io.github.artemiuss.notes.sync.Drive
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.Environment
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.RemoteRevision
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.sync.TextStore
import io.github.artemiuss.notes.sync.Tx
import java.io.IOException

fun pendingIntent(): PendingIntent {
    val context = ApplicationProvider.getApplicationContext<Context>()
    return PendingIntent.getActivity(context, 0, Intent(context, Activity::class.java), PendingIntent.FLAG_IMMUTABLE)
}

/** Play services with the accounts on the phone. A token is the address of its account and a number. */
class FakeGoogle : GoogleAuthorization {
    val accounts = mutableSetOf("one@example.com", "two@example.com")
    val agreed = mutableSetOf<String>()
    val asked = ArrayList<String?>()
    val cleared = ArrayList<String>()
    var offline = false
    val screen = pendingIntent().intentSender
    private var number = 1

    override fun request(account: String?): Access {
        asked += account
        if (offline) throw IOException("offline")
        return when (account) {
            null -> Access.Needed(screen)
            !in accounts -> Access.Unavailable
            !in agreed -> Access.Needed(screen)
            else -> Access.Granted("$account $number")
        }
    }

    /** The user chooses [account] on the screen and agrees. */
    fun choose(account: String): Intent {
        agreed += account
        return Intent().putExtra("account", account)
    }

    override fun result(data: Intent): String? = data.getStringExtra("account")?.let { "$it $number" }

    override fun clearToken(token: String) {
        if (offline) throw IOException("offline")
        cleared += token
        number++
    }
}

fun emailOf(token: String) = token.substringBefore(' ')

class FakeDatabase : Database {
    val notes = LinkedHashMap<String, Note>()
    val saved = LinkedHashMap<String, Saved>()
    var folder: String? = null

    override fun <T> transaction(block: Tx.() -> T): T = synchronized(this) { tx.block() }

    private val tx = object : Tx {
        override var folderId: String?
            get() = folder
            set(value) {
                folder = value
            }

        override fun notes() = notes.values.toList()

        override fun note(id: String) = notes[id]

        override fun put(note: Note) {
            notes[note.id] = note
        }

        override fun removeNote(id: String) {
            notes -= id
        }

        override fun saved() = saved.values.toList()

        override fun put(saved: Saved) {
            this@FakeDatabase.saved[saved.id] = saved
        }

        override fun removeSaved(id: String) {
            saved -= id
        }

        override fun log(event: Event) = Unit
    }
}

class FakeTexts : TextStore {
    private val texts = HashMap<TextHash, ByteArray>()

    override fun put(hash: TextHash, bytes: ByteArray) {
        texts[hash] = bytes
    }

    override fun get(hash: TextHash) = texts[hash]

    override fun hashes() = texts.keys.toSet()

    override fun remove(hash: TextHash) {
        texts -= hash
    }
}

class FakeEnvironment : Environment {
    private var last = 0
    override val deviceName = "Phone"

    override fun now() = 0L

    override fun newId() = "id-${++last}"

    override fun timeForName() = "2026-12-29 14-03"
}

/** Folders in Drive. Like the real one, it answers with the ID of My Drive also to requests that call it `root`. */
class FakeFolders : DriveFolders {
    val all = LinkedHashMap<String, RemoteFile>()
    var offline = false

    /** The next creation is carried out, but its answer is lost. */
    var loseAnswer = false

    /** New folders are not in the lists yet. */
    var listsAreBehind = false
    var refusal: DriveException? = null
    var creations = 0
    private var last = 0

    init {
        add("my-drive", "My Drive", null)
    }

    fun add(id: String, name: String, parent: String?): RemoteFile =
        RemoteFile(id, name, null, null, setOfNotNull(parent)).also { all[id] = it }

    fun names(parent: String = "my-drive") = all.values.filter { parent in it.parents && !it.trashed }.map { it.name }

    private fun real(id: String) = if (id == "root") "my-drive" else id

    private fun answer() {
        if (offline) throw DriveException("offline")
    }

    override fun folders(parentId: String): List<RemoteFile> {
        answer()
        return all.values.filter { real(parentId) in it.parents && !it.trashed && !(listsAreBehind && it.id.startsWith("new-")) }
    }

    override fun get(id: String): RemoteFile? {
        answer()
        return all[real(id)]
    }

    override fun newId(): String {
        answer()
        return "new-${++last}"
    }

    override fun create(parentId: String, id: String, name: String): RemoteFile? {
        answer()
        creations++
        refusal?.let { throw it }
        check(parentId in all) { "Not a real ID: $parentId" }
        if (id in all) return null
        val folder = add(id, name, parentId)
        if (loseAnswer) {
            loseAnswer = false
            throw DriveException("the answer was lost")
        }
        return folder
    }
}

/** Answers only [get], from [files]. */
class FakeDrive : Drive {
    val files = listOf("folder-1", "folder-2").associateWithTo(HashMap()) { RemoteFile(it, "notes", null, null, emptySet()) }
    var offline = false

    override fun get(fileId: String): RemoteFile? {
        if (offline) throw DriveException("offline")
        return files[fileId]
    }

    override fun revisions(fileId: String): List<RemoteRevision> = refuse()
    override fun list(folderId: String): List<RemoteFile> = refuse()
    override fun newFileId(): String = refuse()
    override fun create(folderId: String, fileId: String, name: String, bytes: ByteArray): RemoteFile = refuse()
    override fun update(fileId: String, name: String, bytes: ByteArray): RemoteFile = refuse()
    override fun rename(fileId: String, name: String): RemoteFile = refuse()
    override fun setTrashed(fileId: String, trashed: Boolean): RemoteFile = refuse()
    override fun download(fileId: String): ByteArray = refuse()
    override fun downloadRevision(fileId: String, revisionId: String): ByteArray = refuse()

    private fun refuse(): Nothing = throw DriveException("offline")
}
