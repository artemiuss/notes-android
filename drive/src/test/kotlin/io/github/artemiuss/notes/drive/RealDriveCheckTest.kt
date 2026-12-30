package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.DriveException
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** A rehearsal of `:drive:realDriveCheck` against a fake Drive on this computer. */
class RealDriveCheckTest {
    private val fake = FakeDrive()
    private val server = MockWebServer().apply { dispatcher = fake }
    private val http = OkHttpClient()
    private lateinit var config: Path
    private val root = fake.add("notes-sync-test", "my-drive", FOLDER_TYPE)
    private val notes = fake.add("notes", "my-drive", FOLDER_TYPE)
    private val private = fake.add("private.md", notes.id, "text/markdown", "private".toByteArray())

    @BeforeTest
    fun start() {
        server.start()
        config = createTempDirectory("notes-real-check-")
        (config / "e2-client.json").writeText(
            """{"installed":{"client_id":"id","client_secret":"the-client-secret"}}""",
        )
        // The time has not come yet, but the fake Drive does not accept this token any more.
        (config / "e2-token.json").writeText(
            """{"access_token":"old-token","refresh_token":"the-refresh-token",""" +
                """"expires_at":99999999999.5,"scope":"drive"}""",
        )
    }

    @OptIn(ExperimentalPathApi::class)
    @AfterTest
    fun stop() {
        server.close()
        config.deleteRecursively()
    }

    private fun baseUrl() = server.url("/").toString().removeSuffix("/")

    private fun tokens() = SavedTokens(config, http, "${baseUrl()}/token")

    @Test
    fun `the check passes and changes only its own folder`() {
        val before = (config / "e2-token.json").readText()

        RealDriveCheck(tokens(), http, baseUrl()) {}.run()

        val folder = fake.files.values.single { it.name.startsWith("stage2-") }
        assertEquals(root.id, folder.parent)
        assertTrue(folder.trashed)
        assertEquals("POST" to root.id, fake.changes.first())
        assertEquals("PATCH" to folder.id, fake.changes.last())
        val subfolders = fake.files.values.filter { it.parent == folder.id && it.type == FOLDER_TYPE }.map { it.id }
        assertEquals(2, subfolders.size)
        val inside = fake.files.values.filter { it.parent in subfolders + folder.id }.map { it.id } + folder.id
        assertTrue(fake.changes.drop(1).all { it.second in inside })
        assertEquals(before, (config / "e2-token.json").readText())
    }

    @Test
    fun `the folder goes to the trash after a failure too`() {
        val check = RealDriveCheck(tokens(), http, baseUrl()) {}
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.url.encodedPath.endsWith("/revisions")) MockResponse(code = 500)
                else fake.dispatch(request)
        }
        assertFailsWith<DriveException> { check.run() }
        assertTrue(fake.files.values.single { it.name.startsWith("stage2-") }.trashed)
    }

    @Test
    fun `the guard refuses changes outside the folder`() {
        val guard = Guard(GoogleDrive(http, tokens(), baseUrl()), "stage2-test")
        val guarded = http.newBuilder().addInterceptor(guard).build()
        val drive = GoogleDrive(guarded, tokens(), baseUrl())
        val folder = fake.add("stage2-test", root.id, FOLDER_TYPE)
        val own = fake.add("own.md", folder.id, "text/markdown", "own".toByteArray())

        fun move(fileId: String, to: String) {
            val url = "${baseUrl()}/drive/v3/files/$fileId?addParents=$to"
            val body = "{}".toRequestBody()
            guarded.newCall(Request.Builder().url(url).patch(body).build()).execute().close()
        }

        fun refused(change: () -> Unit) {
            assertFailsWith<IllegalStateException> { change() }
        }
        guard.root = root.id
        refused { drive.rename(own.id, "too early.md") }
        guard.folder = folder.id
        refused { drive.update(private.id, "private.md", ByteArray(0)) }
        refused { drive.rename(private.id, "x.md") }
        refused { drive.setTrashed(private.id, true) }
        refused { drive.setTrashed(root.id, true) }
        refused { drive.create(notes.id, "new-id", "x.md", ByteArray(0)) }
        refused { drive.rename(folder.id, "x") }
        refused { drive.createFolder(MY_DRIVE, "new-id", "x") }
        refused { drive.createFolder(notes.id, "new-id", "x") }
        refused { move(own.id, notes.id) }
        refused { move(private.id, folder.id) }
        refused { drive.setTrashed(folder.id, false) }
        assertEquals(emptyList(), fake.changes)

        drive.rename(own.id, "renamed.md")
        drive.create(folder.id, "new-id", "x.md", ByteArray(0))
        drive.setTrashed(folder.id, true)
        assertEquals(3, fake.changes.size)
    }
}
