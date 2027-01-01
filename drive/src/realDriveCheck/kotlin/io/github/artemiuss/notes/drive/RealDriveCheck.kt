package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.textHash
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.Path
import kotlin.io.path.div
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Run with `./gradlew :drive:realDriveCheck`. */
public fun main() {
    val http = OkHttpClient()
    val tokens = SavedTokens(Path(System.getProperty("user.home")) / ".config" / "notes-android", http)
    check("https://www.googleapis.com/auth/drive" in tokens.scopes) { "The sign-in of E2 has no full Drive access" }
    RealDriveCheck(tokens, http).run()
}

/**
 * Checks [GoogleDrive] and the sync engine against a real Drive.
 *
 * Everything happens in a new folder `notes-sync-test/stage2-<time>`, which goes to the Drive trash at the end, also
 * after a failure. [Guard] refuses any other change.
 */
internal class RealDriveCheck(
    private val tokens: AccessTokens,
    http: OkHttpClient,
    private val baseUrl: String = "https://www.googleapis.com",
    private val pause: (Long) -> Unit = Thread::sleep,
) {
    private val folderName = "stage2-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    private val guard = Guard(GoogleDrive(http, tokens, baseUrl, pause), folderName)
    private val guarded = http.newBuilder().addInterceptor(guard).build()
    private val requests = Requests(guarded, tokens, pause)
    private val drive = GoogleDrive(guarded, tokens, baseUrl, pause)

    fun run() {
        guard.root = findRoot()
        val folder = createFolder(guard.root!!, folderName)
        guard.folder = folder
        println("Working in $ROOT_NAME/$folderName")
        val problem = runCatching {
            checkMethods(folder)
            checkFolders(folder)
            checkSync(folder)
            observeTrash(folder)
        }.exceptionOrNull()
        try {
            eventually("the test folder is in the Drive trash") {
                try {
                    drive.setTrashed(folder, true).explicitlyTrashed
                } catch (_: DriveException) {
                    false
                }
            }
        } catch (e: IllegalStateException) {
            problem?.addSuppressed(e) ?: throw e
        }
        if (problem != null) throw problem
        println("Everything is as expected. Changes sent: ${guard.changes}")
    }

    // --- the folder ----------------------------------------------------------------------------------------------

    private fun findRoot(): String {
        val found = drive.search(
            "name = '$ROOT_NAME' and mimeType = '$FOLDER_TYPE' and trashed = false and 'me' in owners",
        ).filter { it.name == ROOT_NAME }   // the search ignores case
        check(found.size == 1) { "$ROOT_NAME folders in Drive: ${found.size}, exactly one is needed" }
        return found.single().id
    }

    private fun createFolder(parent: String, name: String): String =
        drive.createFolder(parent, drive.newFileId(), name)!!.id

    // --- every method --------------------------------------------------------------------------------------------

    private fun checkMethods(folder: String) {
        val name = "Проба 'один' \\ 🙂.md"
        val first = "Привет\r\nмир 🙂\r\nno newline at the end".toByteArray()
        val second = "Second text\n".toByteArray()

        val id = drive.newFileId()
        expect("a file that was not created yet is not found", drive.get(id) == null)
        val created = drive.create(folder, id, name, first)!!
        expect("create returns the ID, name, MD5, revision and folder") {
            created.id == id && created.name == name && created.text == textHash(first) && created.revisionId != null &&
                created.parents == setOf(folder) && !created.trashed && !created.explicitlyTrashed
        }
        expect("a second creation with the same ID is recognized", drive.create(folder, id, name, second) == null)
        expect("get returns the first text", drive.get(id)?.text == textHash(first))
        expect("download returns the same bytes", drive.download(id).contentEquals(first))

        val updated = drive.update(id, name, second)
        expect("update makes a new revision") {
            updated.text == textHash(second) && updated.revisionId != created.revisionId && updated.name == name
        }
        eventually("both revisions are listed") {
            drive.revisions(id).map { it.text }.toSet() == setOf(textHash(first), textHash(second))
        }
        val old = drive.revisions(id).first { it.text == textHash(first) }
        expect("an old revision can be downloaded", drive.downloadRevision(id, old.id).contentEquals(first))

        val renamed = drive.rename(id, "Renamed – проба.md")
        expect("rename changes only the name") {
            renamed.name == "Renamed – проба.md" && renamed.text == updated.text && renamed.parents == setOf(folder)
        }
        eventually("list shows the file") { drive.list(folder).any { it.id == id && it.name == renamed.name } }

        val trashed = drive.setTrashed(id, true)
        expect("the file can be trashed", trashed.trashed && trashed.explicitlyTrashed && trashed.text == updated.text)
        eventually("list does not show a trashed file") { drive.list(folder).none { it.id == id } }
        expect("get shows that the file is trashed", drive.get(id)?.explicitlyTrashed == true)
        expect("the file can be taken out of the trash", !drive.setTrashed(id, false).trashed)

        val empty = drive.newFileId()
        val nothing = ByteArray(0)
        expect("an empty text can be created") {
            drive.create(folder, empty, "empty.txt", nothing)?.text == textHash(nothing)
        }
        expect("an empty text can be downloaded", drive.download(empty).isEmpty())
        drive.update(empty, "empty.txt", second)
        expect("an update keeps the type of a .txt file", mimeType(empty) == "text/plain")
        expect("a text can be replaced by an empty one", drive.update(empty, "empty.txt", nothing).text == textHash(nothing))

        for (file in listOf(id, empty)) drive.setTrashed(file, true)
        eventually("the folder is empty again") { drive.list(folder).isEmpty() }
    }

    /** What "New folder" in the app relies on. My Drive itself is only read here. */
    private fun checkFolders(folder: String) {
        val myDrive = drive.get(MY_DRIVE)
        expect("My Drive has an ID of its own", myDrive != null && myDrive.id != MY_DRIVE && !myDrive.trashed)
        val top = drive.folders().first()
        expect("the folders in My Drive are listed and have this ID as their parent", myDrive!!.id in top.parents)

        val name = "Папка 'один' – \"два\" 🙂"
        val id = drive.newFileId()
        val created = drive.createFolder(folder, id, name)!!
        expect("createFolder returns the ID, name and parent") {
            created.id == id && created.name == name && created.parents == setOf(folder) && created.text == null &&
                !created.trashed
        }
        expect("it is a folder", mimeType(id) == FOLDER_TYPE)
        expect("a second folder with the same ID is refused", drive.createFolder(folder, id, name) == null)
        expect("the name of the refused request does not matter", drive.createFolder(folder, id, "Other") == null)
        expect("the first folder stays as it was", drive.get(id)?.let { it.name == name && !it.trashed } == true)
        eventually("the folder is listed once") { drive.folders(folder).map { it.id to it.name } == listOf(id to name) }

        drive.setTrashed(id, true)
        eventually("a trashed folder is not listed") { drive.folders(folder).isEmpty() }
        observe("create a folder with the ID of one in the trash") {
            val again = drive.createFolder(folder, id, name)
            if (again == null) "refused, the ID is in use" else "accepted, ${again.state()}"
        }
    }

    private fun mimeType(fileId: String): String {
        val url = "$baseUrl/drive/v3/files/$fileId?fields=mimeType".toHttpUrl()
        return requests.send(Request(url), Repeat.TEMPORARY, Subject.FILE) {
            parseJson(it.bytes(100_000)!!)!!.string("mimeType")
        }
    }

    // --- two phones ----------------------------------------------------------------------------------------------

    private fun checkSync(folder: String) {
        val a = Phone("Phone A", drive, folder)
        val b = Phone("Phone B", drive, folder)

        a.notes.create("План.md", "Раз\r\nДва\r\n".toByteArray())
        a.notes.create("Shopping 'list'.txt", "milk\n".toByteArray())
        a.notes.create("Delete me.md", "Not needed 🙂\n".toByteArray())
        a.sync()
        b.syncUntil("new notes reach the other phone") { contents().size == 3 && contents() == a.contents() }

        a.edit("План.md", "Раз\r\nДва\r\nТри\r\n")
        a.sync()
        b.syncUntil("an edit reaches the other phone") { contents() == a.contents() }

        a.edit("Shopping 'list'.txt", "milk\nbread\n")
        a.sync()
        b.edit("Shopping 'list'.txt", "milk\neggs\n")
        b.syncUntil("a conflict keeps both texts") {
            note("Shopping 'list'.txt").text == textHash("milk\nbread\n".toByteArray()) &&
                notes.list().single { "(conflict, Phone B" in it.name }.text == textHash("milk\neggs\n".toByteArray())
        }
        a.syncUntil("the conflict copy reaches the other phone") { contents().size == 4 && contents() == b.contents() }

        b.notes.rename(b.note("План.md").id, "План на 2027.md")
        b.sync()
        a.syncUntil("a new name reaches the other phone") { contents() == b.contents() }

        a.note("Delete me.md").let { a.notes.delete(it.id, it.text) }
        a.sync()
        b.syncUntil("a deletion reaches the other phone") { contents().size == 3 && contents() == a.contents() }

        val removed = b.notes.saved().single { it.kind == Saved.Kind.REMOVED_IN_DRIVE }
        b.notes.restore(removed.id)
        b.sync()
        a.syncUntil("a restored note reaches the other phone") { contents().size == 4 && contents() == b.contents() }

        eventually("the folder has the same notes") {
            drive.list(folder).map { it.name to it.text }.sortedBy { "$it" } == a.contents()
        }
        val files = drive.list(folder).toSet()
        val changes = guard.changes
        for (phone in listOf(a, b, a)) phone.sync()
        expect("a further run changes nothing") {
            guard.changes == changes && drive.list(folder).toSet() == files && a.contents() == b.contents()
        }
    }

    private fun Phone.syncUntil(what: String, condition: Phone.() -> Boolean) = eventually(what) {
        sync()
        condition()
    }

    // --- what Drive does with the trash --------------------------------------------------------------------------

    /** Prints answers to open questions. Whatever Drive does, the check does not fail. */
    private fun observeTrash(folder: String) {
        val text = "observation\n".toByteArray()

        observe("update of a file in the trash") {
            val file = drive.create(folder, drive.newFileId(), "trashed.md", text)!!
            drive.setTrashed(file.id, true)
            val updated = drive.update(file.id, file.name, "changed\n".toByteArray())
            "accepted, text ${if (updated.text != file.text) "changed" else "not changed"}, ${updated.state()}"
        }

        var trash = ""
        observe("folder in the trash") {
            trash = createFolder(folder, "trashed folder")
            guard.subfolders += trash
            drive.setTrashed(trash, true).state()
        }
        observe("create in that folder") {
            val created = drive.create(trash, drive.newFileId(), "created.md", text)!!
            "accepted, ${created.state()}, parent as expected: ${created.parents == setOf(trash)}"
        }
        observe("get for a file moved to that folder") {
            val file = drive.create(folder, drive.newFileId(), "moved.md", text)!!
            move(file.id, folder, trash)
            val moved = drive.get(file.id)
            "${moved?.state() ?: "not found"}, parent as expected: ${moved?.parents == setOf(trash)}"
        }
    }

    private fun RemoteFile.state() = "trashed=$trashed, explicitlyTrashed=$explicitlyTrashed"

    /** Sync never moves files, so [GoogleDrive] has no method for it. */
    private fun move(fileId: String, from: String, to: String) {
        val url = "$baseUrl/drive/v3/files/$fileId?addParents=$to&removeParents=$from&fields=id".toHttpUrl()
        val body = "{}".toRequestBody("application/json; charset=UTF-8".toMediaType())
        val request = Request.Builder().url(url).patch(OneShotBody(body)).build()
        requests.send(request, Repeat.NEVER, Subject.FILE) { it.code }
    }

    private fun observe(what: String, action: () -> String) {
        val answer = try {
            action()
        } catch (e: DriveException) {
            "stopped: ${e.message}"
        }
        println("  observed: $what: $answer")
    }

    // --- results -------------------------------------------------------------------------------------------------

    private fun expect(what: String, condition: () -> Boolean) = expect(what, condition())

    private fun expect(what: String, isTrue: Boolean) {
        check(isTrue) { "Not as expected: $what" }
        println("  ok: $what")
    }

    /** A change may take a moment to appear in a list. */
    private fun eventually(what: String, condition: () -> Boolean) {
        repeat(ATTEMPTS) {
            if (condition()) return expect(what, true)
            pause(3000)
        }
        expect(what, false)
    }

    private companion object {
        const val ROOT_NAME = "notes-sync-test"
        const val ATTEMPTS = 20
    }
}
