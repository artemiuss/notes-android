package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.DriveException
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient

/** Refusals, lost responses, repeats and answers that make no sense. */
class FailureTest : ServerTest() {
    private val text = "text".toByteArray()

    private val reads: Map<String, () -> Any?> = mapOf(
        "get" to { drive.get("file-1") },
        "list" to { drive.list("folder-1") },
        "newFileId" to { drive.newFileId() },
        "download" to { drive.download("file-1") },
        "revisions" to { drive.revisions("file-1") },
        "downloadRevision" to { drive.downloadRevision("file-1", "rev-1") },
    )

    private val create: () -> Any? = { drive.create("folder-1", "new-1", SECRET_NAME, text) }

    private val changesOfAFile: Map<String, () -> Any?> = mapOf(
        "update" to { drive.update("file-1", "A.md", text) },
        "rename" to { drive.rename("file-1", SECRET_NAME) },
        "setTrashed" to { drive.setTrashed("file-1", true) },
    )

    private val createFolder: () -> Any? = { drive.createFolder("folder-1", "new-1", SECRET_NAME) }

    private val changes = changesOfAFile + ("create" to create) + ("createFolder" to createFolder)

    private fun failure(action: () -> Any?): DriveException = fails { val unused = action() }

    private fun requestsSentBy(action: () -> Unit): Int {
        val before = server.requestCount
        action()
        return server.requestCount - before
    }

    // --- null ----------------------------------------------------------------------------------------------------

    @Test
    fun `get returns null only for 404 notFound`() {
        refuse(404, "notFound")
        assertNull(drive.get("file-1"))
        refuse(404, "somethingElse")
        failure { drive.get("file-1") }
        answer("<html>Not found</html>", 404)
        failure { drive.get("file-1") }
        refuse(403, "notFound")
        failure { drive.get("file-1") }
        refuse(410, "notFound")
        failure { drive.get("file-1") }
    }

    @Test
    fun `create returns null only for 409 fileIdInUse`() {
        for (create in listOf(create, createFolder)) {
            refuse(409, "fileIdInUse")
            assertNull(create())
            refuse(409, "conflict")
            failure(create)
            answer("", 409)
            failure(create)
            refuse(400, "fileIdInUse")
            failure(create)
        }
    }

    @Test
    fun `404 for any other request is an error of this file`() {
        for (action in (reads - "get" - "list" - "newFileId" + changesOfAFile).values) {
            refuse(404, "notFound")
            assertTrue(failure(action).onlyThisFile)
        }
    }

    @Test
    fun `a missing folder does not concern only one file`() {
        for (create in listOf(create, createFolder)) {
            refuse(404, "notFound")
            assertFalse(failure(create).onlyThisFile)
        }
        refuse(404, "notFound")
        assertFalse(failure { drive.list("folder-1") }.onlyThisFile)
    }

    // --- scope of a refusal --------------------------------------------------------------------------------------

    @Test
    fun `some refusals concern only this file`() {
        val refusals = listOf(
            403 to "insufficientFilePermissions", 403 to "appNotAuthorizedToFile", 403 to "cannotDownloadFile",
            403 to "cannotDownloadAbusiveFile", 403 to "downloadRestrictedForRevision",
            403 to "download_restricted_for_revision", 400 to "badRequest", 413 to "uploadTooLarge",
            403 to "aReasonNobodyKnows",
        )
        for ((status, reason) in refusals) {
            for (action in changes.values + reads.getValue("download") + reads.getValue("downloadRevision")) {
                refuse(status, reason)
                val e = failure(action)
                assertTrue(e.onlyThisFile, "$status $reason")
                assertFalse(e.signInNeeded)
            }
        }
        assertEquals(emptyList(), pauses)
    }

    @Test
    fun `a 403 without a readable reason concerns only this file`() {
        val bodies = listOf("", "<html>Forbidden</html>", "[]", """{"error":"text"}""", """{"error":{"errors":[1]}}""")
        for (body in bodies) {
            answer(body, 403)
            assertTrue(failure { drive.update("file-1", "A.md", text) }.onlyThisFile, body)
        }
    }

    @Test
    fun `other refusals concern all files`() {
        val reasons = listOf(
            "storageQuotaExceeded", "accessNotConfigured", "dailyLimitExceeded", "quotaExceeded", "domainPolicy",
            "activeItemCreationLimitExceeded", "numChildrenInNonRootLimitExceeded",
        )
        for (reason in reasons) {
            for (action in changes.values + reads.getValue("download")) {
                refuse(403, reason)
                val e = failure(action)
                assertFalse(e.onlyThisFile, reason)
                assertFalse(e.signInNeeded, reason)
            }
        }
        assertEquals(emptyList(), pauses)
    }

    @Test
    fun `reasons in the newer error format are understood`() {
        answer("""{"error":{"status":"PERMISSION_DENIED","details":[{"reason":"SERVICE_DISABLED"}]}}""", 403)
        assertFalse(failure { drive.update("file-1", "A.md", text) }.onlyThisFile)
    }

    @Test
    fun `list and newFileId are never about one file`() {
        for (name in listOf("list", "newFileId")) {
            refuse(403, "aReasonNobodyKnows")
            assertFalse(failure(reads.getValue(name)).onlyThisFile)
        }
    }

    @Test
    fun `missing access to Drive needs a new sign-in`() {
        refuse(403, "insufficientPermissions")
        val e = failure { drive.get("file-1") }
        assertTrue(e.signInNeeded)
        assertFalse(e.onlyThisFile)
    }

    // --- access token --------------------------------------------------------------------------------------------

    @Test
    fun `a rejected token is replaced once, also for a change`() {
        for (action in listOf(reads.getValue("newFileId"), create, changes.getValue("update"))) {
            val tokens = FakeTokens("old", "new")
            drive = GoogleDrive(OkHttpClient(), tokens, server.url("/").toString()) { pauses += it }
            refuse(401, "authError")
            answer("""{"ids":["x"],${fileJson().drop(1)}""")
            assertNotNull(action())
            val (first, second) = listOf(request(), request())
            assertEquals("Bearer old", first.headers["Authorization"])
            assertEquals("Bearer new", second.headers["Authorization"])
            assertEquals(listOf("old"), tokens.rejected)
            assertEquals(first.target, second.target)
            // The multipart boundary is part of the request, so the bodies are equal too.
            assertEquals(first.body, second.body)
        }
        assertEquals(emptyList(), pauses)
    }

    @Test
    fun `a second rejection needs a new sign-in`() {
        for ((name, action) in reads + changes) {
            drive = GoogleDrive(OkHttpClient(), FakeTokens("1", "2", "3"), server.url("/").toString())
            repeat(2) { refuse(401, "authError") }
            val sent = requestsSentBy {
                val e = failure(action)
                assertTrue(e.signInNeeded, name)
                assertFalse(e.onlyThisFile, name)
            }
            assertEquals(2, sent, name)
        }
    }

    @Test
    fun `without a token nothing is sent`() {
        drive = GoogleDrive(OkHttpClient(), FakeTokens(), server.url("/").toString())
        assertTrue(failure { drive.get("file-1") }.signInNeeded)
        assertNoMoreRequests()
    }

    @Test
    fun `no fresh token after a rejection needs a new sign-in`() {
        drive = GoogleDrive(OkHttpClient(), FakeTokens("only"), server.url("/").toString())
        refuse(401, "authError")
        assertTrue(failure { drive.update("file-1", "A.md", text) }.signInNeeded)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a token that cannot be had at the moment does not need a new sign-in`() {
        val offline = object : AccessTokens {
            override fun current(): String = throw IOException("offline")

            override fun renew(rejected: String): String = throw IOException("offline")
        }
        drive = GoogleDrive(OkHttpClient(), offline, server.url("/").toString())
        val e = failure { drive.get("file-1") }
        assertFalse(e.signInNeeded)
        assertFalse(e.onlyThisFile)
    }

    // --- repeats -------------------------------------------------------------------------------------------------

    @Test
    fun `a read is repeated after temporary failures`() {
        refuse(429, "rateLimitExceeded")
        refuse(403, "userRateLimitExceeded")
        answer("", 503)
        loseResponse()
        answer(text)
        assertContentEquals(text, drive.download("file-1"))
        assertEquals(5, server.requestCount)
        assertEquals(4, pauses.size)
        for ((n, pause) in pauses.withIndex()) assertTrue(pause in (1000L shl n)..(1000L shl n) + 1000, "$pauses")
    }

    @Test
    fun `every read gives up after five attempts`() {
        for ((name, action) in reads) {
            pauses.clear()
            repeat(5) { answer("", 500) }
            assertEquals(5, requestsSentBy { assertFalse(failure(action).onlyThisFile, name) }, name)
            assertEquals(4, pauses.size, name)
        }
    }

    @Test
    fun `a read whose body breaks off is repeated`() {
        server.enqueue(
            MockResponse.Builder().body("x".repeat(100_000)).onResponseBody(SocketEffect.CloseSocket()).build(),
        )
        answer(text)
        assertContentEquals(text, drive.download("file-1"))
        assertEquals(1, pauses.size)
    }

    @Test
    fun `Retry-After is honoured within a limit`() {
        refuse(429, "rateLimitExceeded", "Retry-After" to "42")
        answer(
            "", 503,
            "Date" to "Tue, 29 Dec 2026 12:00:00 GMT", "Retry-After" to "Tue, 29 Dec 2026 12:00:50 GMT",
        )
        answer("", 503, "Retry-After" to "soon")
        answer(text)
        drive.download("file-1")
        assertEquals(listOf(42_000L, 50_000L), pauses.take(2))
        assertTrue(pauses[2] in 4000L..5000L)

        refuse(429, "rateLimitExceeded", "Retry-After" to "3600")
        failure { drive.download("file-1") }
        assertEquals(3, pauses.size)
    }

    @Test
    fun `a change is not repeated when its outcome is unknown`() {
        for ((name, action) in changes) for (status in listOf(500, 502, 503, 504, 408)) {
            answer("", status, "Retry-After" to "0")   // OkHttp itself would repeat a 503 like this one
            val sent = requestsSentBy { assertFalse(failure(action).onlyThisFile, "$name $status") }
            assertEquals(1, sent, "$name $status")
        }
        assertEquals(emptyList(), pauses)
    }

    @Test
    fun `a change whose response was lost is not repeated`() {
        for ((name, action) in changes) {
            // This leaves an open connection. By default, OkHttp repeats a request that fails on such a connection.
            answer(fileJson())
            drive.get("file-1")
            loseResponse()
            val sent = requestsSentBy {
                val e = failure(action)
                assertFalse(e.onlyThisFile, name)
                assertFalse(e.signInNeeded, name)
            }
            assertEquals(1, sent, name)
        }
        assertEquals(emptyList(), pauses)
    }

    @Test
    fun `a change is not redirected`() {
        for ((name, action) in changes) for (status in listOf(301, 302, 303, 307, 308)) {
            answer("", status, "Location" to "/elsewhere")
            val sent = requestsSentBy { assertFalse(failure(action).onlyThisFile, "$name $status") }
            assertEquals(1, sent, "$name $status")
        }
    }

    @Test
    fun `a creation is repeated after a rate limit`() {
        for (create in listOf(create, createFolder)) {
            pauses.clear()
            refuse(429, "rateLimitExceeded", "Retry-After" to "7")
            refuse(403, "rateLimitExceeded")
            answer(fileJson("new-1"))
            assertEquals(3, requestsSentBy { assertNotNull(create()) })
            assertEquals(2, pauses.size)
            assertEquals(7000, pauses[0])
        }
    }

    @Test
    fun `other changes are not repeated after a rate limit`() {
        for ((name, action) in changesOfAFile) for (status in listOf(403, 429)) {
            refuse(status, "userRateLimitExceeded")
            assertEquals(1, requestsSentBy { assertFalse(failure(action).onlyThisFile, name) }, name)
        }
        assertEquals(emptyList(), pauses)
    }

    @Test
    fun `an interrupted pause ends the request`() {
        drive = GoogleDrive(OkHttpClient(), tokens, server.url("/").toString()) { throw InterruptedException() }
        answer("", 500)
        failure { drive.get("file-1") }
        assertTrue(Thread.interrupted())
        assertEquals(1, server.requestCount)
    }

    // --- answers that make no sense ------------------------------------------------------------------------------

    @Test
    fun `an incomplete listing is an error`() {
        val file = fileJson()
        answer("""{"incompleteSearch":true,"files":[$file]}""")
        failure { drive.list("folder-1") }
        // The second page is incomplete, refused or not valid.
        for (second in listOf("""{"incompleteSearch":true,"files":[]}""", """{"files":[]}""", "{}", "", "[]")) {
            answer("""{"incompleteSearch":false,"nextPageToken":"p2","files":[$file]}""")
            answer(second)
            failure { drive.list("folder-1") }
        }
        answer("""{"incompleteSearch":false,"nextPageToken":"p2","files":[$file]}""")
        refuse(400, "badRequest")
        assertFalse(failure { drive.list("folder-1") }.onlyThisFile)
    }

    @Test
    fun `the same page again is an error`() {
        repeat(2) { answer("""{"incompleteSearch":false,"nextPageToken":"p","files":[]}""") }
        failure { drive.list("folder-1") }
        repeat(2) { answer("""{"nextPageToken":"p","revisions":[]}""") }
        failure { drive.revisions("file-1") }
    }

    @Test
    fun `an incomplete list of subfolders is an error`() {
        answer("""{"incompleteSearch":true,"files":[]}""")
        failure { drive.folders() }
        answer("""{"incompleteSearch":false,"nextPageToken":"p2","files":[]}""")
        refuse(404, "notFound")
        assertFalse(failure { drive.folders() }.onlyThisFile)
    }

    @Test
    fun `an answer without the address of the account is an error`() {
        for (json in listOf("{}", """{"user":null}""", """{"user":{}}""", """{"user":{"emailAddress":1}}""", "")) {
            answer(json)
            assertFalse(failure { drive.accountEmail() }.onlyThisFile, json)
        }
        refuse(403, "insufficientPermissions")
        assertTrue(failure { drive.accountEmail() }.signInNeeded)
    }

    @Test
    fun `a listed file without its folder is an error`() {
        answer("""{"incompleteSearch":false,"files":[${fileJson().replace(""""parents":["folder-1"],""", "")}]}""")
        failure { drive.list("folder-1") }
    }

    @Test
    fun `a file with a missing or wrong field is an error`() {
        val good = fileJson()
        val bad = listOf(
            good.replace(""""id":"file-1",""", ""),
            good.replace(""""id":"file-1"""", """"id":1"""),
            good.replace(""""id":"file-1"""", """"id":"""""),
            good.replace(""""name":"Note.md",""", ""),
            good.replace(""""trashed":false,""", ""),
            good.replace(""""trashed":false""", """"trashed":"false""""),
            good.replace(""""explicitlyTrashed":false,""", ""),
            good.replace("""["folder-1"]""", """"folder-1""""),
            good.replace("""["folder-1"]""", "[null]"),
            good.replace(MD5, "not an MD5"),
            good.dropLast(1),
            "null",
            "",
        )
        for (json in bad) {
            assertTrue(json != good)
            for (action in changes.values + { drive.get("file-1") }) {
                answer(json)
                val e = failure(action)
                assertFalse(e.onlyThisFile, json)
            }
        }
        assertEquals(emptyList(), pauses)
    }

    @Test
    fun `an uploaded text without an MD5 is an error`() {
        for (action in listOf(create, changes.getValue("update"))) {
            answer(fileJson(md5 = null))
            failure(action)
        }
    }

    @Test
    fun `an answer without IDs is an error`() {
        for (json in listOf("{}", """{"ids":[]}""", """{"ids":[""]}""", """{"ids":[1]}""")) {
            answer(json)
            failure { drive.newFileId() }
        }
    }

    @Test
    fun `a revision without an ID is an error`() {
        for (json in listOf("{}", """{"revisions":[{"md5Checksum":"$MD5"}]}""")) {
            answer(json)
            failure { drive.revisions("file-1") }
        }
    }

    @Test
    fun `invalid UTF-8 is not JSON`() {
        val (before, after) = fileJson(name = "|").split("|")
        answer(before.toByteArray() + byteArrayOf(-1) + after.toByteArray())
        failure { drive.get("file-1") }
    }

    // --- size ----------------------------------------------------------------------------------------------------

    @Test
    fun `a text may have up to 5 MB`() {
        val largest = ByteArray(5_000_000) { it.toByte() }
        answer(largest)
        assertContentEquals(largest, drive.download("file-1"))
        answer(fileJson())
        drive.update("file-1", "A.md", largest)
        val sent = server.requestCount

        val tooLarge = largest + 0
        assertTrue(failure { drive.update("file-1", "A.md", tooLarge) }.onlyThisFile)
        assertTrue(failure { drive.create("folder-1", "new-1", "a.md", tooLarge) }.onlyThisFile)
        assertEquals(sent, server.requestCount)

        answer(tooLarge)
        assertTrue(failure { drive.download("file-1") }.onlyThisFile)
        // The length is not always known in advance.
        server.enqueue(MockResponse.Builder().chunkedBody(okio.Buffer().write(tooLarge), 100_000).build())
        assertTrue(failure { drive.downloadRevision("file-1", "rev-1") }.onlyThisFile)
        assertEquals(emptyList(), pauses)
    }

    // --- privacy -------------------------------------------------------------------------------------------------

    @Test
    fun `messages have no tokens, names or texts`() {
        val secret = "secret-text"
        val actions = listOf<() -> Any?>(
            { drive.create("folder-1", "new-1", SECRET_NAME, secret.toByteArray()) },
            { drive.createFolder("folder-1", "new-1", "$SECRET_NAME $secret") },
            { drive.rename("file-1", SECRET_NAME) },
            { drive.update("file-1", "A.md", secret.toByteArray()) },
        )
        val responses = listOf(
            { refuse(403, "storageQuotaExceeded") },
            { refuse(403, "A reason with $SECRET_NAME") },
            { answer("""{"name":"$SECRET_NAME" broken""") },
            { answer(fileJson(name = SECRET_NAME, md5 = secret)) },
            { answer("$SECRET_NAME $secret", 500) },
            { loseResponse() },
        )
        for (action in actions) for (respond in responses) {
            respond()
            val everything = failure(action).stackTraceToString()
            for (private in listOf(SECRET_NAME, secret, "token-1")) assertFalse(private in everything, everything)
        }
        refuse(403, "storageQuotaExceeded")
        assertEquals("Drive refused the request: 403 storageQuotaExceeded", failure(create).message)
    }
}
