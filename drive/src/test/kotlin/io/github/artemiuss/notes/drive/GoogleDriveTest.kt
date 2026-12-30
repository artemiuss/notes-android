package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.RemoteRevision
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import mockwebserver3.RecordedRequest

private const val FIELDS = "id,name,md5Checksum,headRevisionId,trashed,explicitlyTrashed,parents,modifiedTime"

/** What is sent for each method, and how a good answer is read. */
class GoogleDriveTest : ServerTest() {
    private val name = "Заметка \"раз\" 🙂.md"
    private val text = "Привет\r\nмир 🙂\r\n\r\nend".toByteArray()

    private fun RecordedRequest.assertIs(method: String, path: String, vararg query: Pair<String, String>) {
        assertEquals(method, this.method)
        assertEquals(path, url.encodedPath)
        assertEquals(query.toMap(), url.queryParameterNames.associateWith { url.queryParameterValues(it).single() })
        assertEquals(listOf("Bearer token-1"), headers.values("Authorization"))
        if (method == "GET") assertEquals(0, bodySize)
    }

    private fun RecordedRequest.assertBodyIs(contentType: String, bytes: ByteArray) {
        assertEquals(contentType, headers["Content-Type"])
        assertContentEquals(bytes, body!!.toByteArray())
    }

    @Test
    fun `get asks for one file`() {
        answer(fileJson(name = "Имя 🙂.md"))
        assertEquals(RemoteFile("file-1", "Имя 🙂.md", MD5, "rev-1", setOf("folder-1")), drive.get("file-1"))
        request().assertIs("GET", "/drive/v3/files/file-1", "fields" to FIELDS)
    }

    @Test
    fun `the date is read in any time zone`() {
        val times = mapOf(
            "1970-01-01T00:00:01.234Z" to 1234L,
            "1970-01-01T02:00:01+02:00" to 1000L,
        )
        for ((time, millis) in times) {
            answer(fileJson().dropLast(1) + ""","modifiedTime":"$time"}""")
            assertEquals(millis, drive.get("file-1")!!.modifiedAt)
        }
    }

    @Test
    fun `a missing or malformed date is not an error`() {
        for (time in listOf(null, "null", "\"\"", "\"yesterday\"", "\"2026-02-30T00:00:00Z\"", "5", "{}")) {
            answer(fileJson().dropLast(1) + time?.let { ""","modifiedTime":$it""" }.orEmpty() + "}")
            assertEquals(RemoteFile("file-1", "Note.md", MD5, "rev-1", setOf("folder-1")), drive.get("file-1"), time)
        }
    }

    @Test
    fun `folders and Google Docs have no text`() {
        answer(fileJson(md5 = null))
        val file = drive.get("file-1")!!
        assertNull(file.text)
        assertNull(file.revisionId)
    }

    @Test
    fun `a file in a trashed folder is trashed but not explicitly`() {
        answer(fileJson(trashed = true, explicitlyTrashed = false))
        val file = drive.get("file-1")!!
        assertTrue(file.trashed)
        assertFalse(file.explicitlyTrashed)
    }

    @Test
    fun `the root folder has no parents`() {
        answer("""{"id":"root-1","name":"My Drive","trashed":false,"explicitlyTrashed":false}""")
        assertEquals(emptySet(), drive.get("root-1")!!.parents)
    }

    @Test
    fun `list collects all pages`() {
        answer("""{"incompleteSearch":false,"nextPageToken":"p/2=","files":[${fileJson("a")},${fileJson("b")}]}""")
        answer("""{"incompleteSearch":false,"nextPageToken":"p3","files":[]}""")
        answer("""{"incompleteSearch":false,"files":[${fileJson("c", md5 = null)}]}""")

        assertEquals(listOf("a", "b", "c"), drive.list("folder-1").map { it.id })

        val query = arrayOf(
            "q" to "'folder-1' in parents and trashed = false",
            "fields" to "nextPageToken,incompleteSearch,files($FIELDS)",
            "pageSize" to "1000",
        )
        request().assertIs("GET", "/drive/v3/files", *query)
        request().assertIs("GET", "/drive/v3/files", *query, "pageToken" to "p/2=")
        request().assertIs("GET", "/drive/v3/files", *query, "pageToken" to "p3")
        assertNoMoreRequests()
    }

    @Test
    fun `the folder ID is escaped in the query`() {
        answer("""{"incompleteSearch":false,"files":[]}""")
        assertEquals(emptyList(), drive.list("""a' or \"""))
        assertEquals("""'a\' or \\' in parents and trashed = false""", request().url.queryParameter("q"))
    }

    @Test
    fun `folders collects all pages of subfolders`() {
        answer("""{"incompleteSearch":false,"nextPageToken":"p2","files":[${fileJson("b", md5 = null)}]}""")
        answer("""{"incompleteSearch":false,"files":[${fileJson("a", name = "Имя", md5 = null)}]}""")
        assertEquals(listOf("b" to "Note.md", "a" to "Имя"), drive.folders("folder-1").map { it.id to it.name })
        val query = arrayOf(
            "q" to "'folder-1' in parents and trashed = false and mimeType = 'application/vnd.google-apps.folder'",
            "fields" to "nextPageToken,incompleteSearch,files($FIELDS)",
            "pageSize" to "1000",
        )
        request().assertIs("GET", "/drive/v3/files", *query)
        request().assertIs("GET", "/drive/v3/files", *query, "pageToken" to "p2")
        assertNoMoreRequests()
    }

    @Test
    fun `folders starts at the root and escapes the ID`() {
        repeat(2) { answer("""{"incompleteSearch":false,"files":[]}""") }
        drive.folders()
        drive.folders("a'b")
        val folders = "in parents and trashed = false and mimeType = 'application/vnd.google-apps.folder'"
        assertEquals("'root' $folders", request().url.queryParameter("q"))
        assertEquals("'a\\'b' $folders", request().url.queryParameter("q"))
    }

    @Test
    fun `createFolder sends the ID, the exact name and the parent`() {
        answer(fileJson("new-1", name = "Заметки", md5 = null))
        val odd = "a\\b/\"c\" 🙂"
        assertEquals("Заметки", drive.createFolder("folder-1", "new-1", odd)!!.name)
        val request = request()
        request.assertIs("POST", "/drive/v3/files", "fields" to FIELDS)
        assertEquals("application/json; charset=UTF-8", request.headers["Content-Type"])
        val expected = """{"id":"new-1","name":"a\\b/\"c\" 🙂","mimeType":"application/vnd.google-apps.folder","parents":["folder-1"]}"""
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(request.body!!.utf8()))
    }

    @Test
    fun `accountEmail asks only for the address`() {
        answer("""{"user":{"emailAddress":"someone@example.com"}}""")
        assertEquals("someone@example.com", drive.accountEmail())
        request().assertIs("GET", "/drive/v3/about", "fields" to "user(emailAddress)")
    }

    @Test
    fun `newFileId asks for one ID`() {
        answer("""{"kind":"drive#generatedIds","space":"drive","ids":["new-1"]}""")
        assertEquals("new-1", drive.newFileId())
        request().assertIs("GET", "/drive/v3/files/generateIds", "count" to "1", "fields" to "ids")
    }

    @Test
    fun `create sends the metadata and the exact bytes`() {
        answer(fileJson("new-1"))
        assertEquals("new-1", drive.create("folder-1", "new-1", name, text)!!.id)

        val request = request()
        request.assertIs("POST", "/upload/drive/v3/files", "uploadType" to "multipart", "fields" to FIELDS)
        val boundary = request.headers["Content-Type"]!!.substringAfter("multipart/related; boundary=")
        val metadata = """{"id":"new-1","name":"Заметка \"раз\" 🙂.md","mimeType":"text/markdown",""" +
            """"parents":["folder-1"]}"""
        request.assertBodyIs(
            "multipart/related; boundary=$boundary",
            "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metadata\r\n".toByteArray() +
                "--$boundary\r\nContent-Type: text/markdown\r\n\r\n".toByteArray() + text +
                "\r\n--$boundary--\r\n".toByteArray(),
        )
    }

    @Test
    fun `a txt file is created as plain text`() {
        answer(fileJson("new-1"))
        drive.create("folder-1", "new-1", "a.TXT", ByteArray(0))
        val body = request().body!!.utf8()
        assertTrue("\"mimeType\":\"text/plain\"" in body)
        assertTrue("Content-Type: text/plain\r\n\r\n\r\n--" in body)
    }

    @Test
    fun `update sends the exact bytes`() {
        answer(fileJson())
        assertEquals(MD5, drive.update("file-1", "A.md", text).text)
        val request = request()
        request.assertIs("PATCH", "/upload/drive/v3/files/file-1", "uploadType" to "media", "fields" to FIELDS)
        request.assertBodyIs("text/markdown", text)
    }

    @Test
    fun `update can send an empty text`() {
        answer(fileJson())
        drive.update("file-1", "A.TXT", ByteArray(0))
        val request = request()
        assertEquals("0", request.headers["Content-Length"])
        request.assertBodyIs("text/plain", ByteArray(0))
    }

    @Test
    fun `rename changes only the name`() {
        answer(fileJson(name = "New.md"))
        assertEquals("New.md", drive.rename("file-1", name).name)
        val request = request()
        request.assertIs("PATCH", "/drive/v3/files/file-1", "fields" to FIELDS)
        request.assertBodyIs("application/json; charset=UTF-8", """{"name":"Заметка \"раз\" 🙂.md"}""".toByteArray())
    }

    @Test
    fun `any name survives the trip through JSON`() {
        val odd = "a\\b/\"c\"\u0001\u2028\t.md"
        answer(fileJson())
        drive.rename("file-1", odd)
        assertEquals(odd, Json.parseToJsonElement(request().body!!.utf8()).asObject().string("name"))
    }

    @Test
    fun `setTrashed moves the file to the trash and back`() {
        answer(fileJson(trashed = true))
        answer(fileJson())
        assertTrue(drive.setTrashed("file-1", true).explicitlyTrashed)
        assertFalse(drive.setTrashed("file-1", false).trashed)
        for (trashed in listOf(true, false)) {
            val request = request()
            request.assertIs("PATCH", "/drive/v3/files/file-1", "fields" to FIELDS)
            request.assertBodyIs("application/json; charset=UTF-8", """{"trashed":$trashed}""".toByteArray())
        }
    }

    @Test
    fun `download returns the exact bytes`() {
        val bytes = byteArrayOf(-17, -69, -65, 0, -1) + text   // a BOM, and bytes that are not UTF-8
        answer(bytes)
        assertContentEquals(bytes, drive.download("file-1"))
        val request = request()
        request.assertIs("GET", "/drive/v3/files/file-1", "alt" to "media")
        assertEquals("identity", request.headers["Accept-Encoding"])
    }

    @Test
    fun `an empty text can be downloaded`() {
        answer(ByteArray(0))
        assertEquals(0, drive.download("file-1").size)
    }

    @Test
    fun `revisions collects all pages`() {
        answer("""{"nextPageToken":"p2","revisions":[{"id":"r1","md5Checksum":"$MD5"}]}""")
        answer("""{"revisions":[{"id":"r2"}]}""")
        assertEquals(listOf(RemoteRevision("r1", MD5), RemoteRevision("r2", null)), drive.revisions("file-1"))
        val query = arrayOf("fields" to "nextPageToken,revisions(id,md5Checksum)", "pageSize" to "1000")
        request().assertIs("GET", "/drive/v3/files/file-1/revisions", *query)
        request().assertIs("GET", "/drive/v3/files/file-1/revisions", *query, "pageToken" to "p2")
    }

    @Test
    fun `downloadRevision returns the exact bytes`() {
        answer(text)
        assertContentEquals(text, drive.downloadRevision("file-1", "rev-1"))
        request().assertIs("GET", "/drive/v3/files/file-1/revisions/rev-1", "alt" to "media")
    }

    @Test
    fun `an ID cannot lead to another address`() {
        for (id in listOf("", ".", "..")) {
            assertTrue(fails { drive.get(id) }.onlyThisFile)
            assertTrue(fails { drive.setTrashed(id, true) }.onlyThisFile)
            assertTrue(fails { drive.downloadRevision("file-1", id) }.onlyThisFile)
        }
        assertNoMoreRequests()
        answer(fileJson())
        drive.get("../about?x=1")
        assertEquals("/drive/v3/files/..%2Fabout%3Fx=1", request().url.encodedPath)
    }
}
