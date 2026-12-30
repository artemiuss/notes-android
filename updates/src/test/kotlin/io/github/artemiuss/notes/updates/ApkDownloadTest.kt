package io.github.artemiuss.notes.updates

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.SocketEffect
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer

class ApkDownloadTest {
    private val gitHub = server()
    private val files = server()
    private val stranger = server()
    private val directory = createTempDirectory("notes-update-").toFile()
    private val file = directory.resolve("update.apk")
    private val bytes = ByteArray(300_000) { (it * 7).toByte() }
    private val release = release(bytes)
    private lateinit var download: ApkDownload

    private fun server() = MockWebServer().apply {
        dispatcher = QueueDispatcher().apply { setFailFast(MockResponse(code = 599)) }
    }

    private fun release(bytes: ByteArray, size: Long = bytes.size.toLong()): Release {
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return assertNotNull(Release.of("v0.4.0", size, sha256))
    }

    @BeforeTest
    fun start() {
        for (server in listOf(gitHub, files, stranger)) server.start()
        val allowed = setOf(gitHub.port, files.port)
        download = ApkDownload(gitHub.url("/").toString()) { it.port in allowed }
    }

    @AfterTest
    fun stop() {
        for (server in listOf(gitHub, files, stranger)) server.close()
        directory.deleteRecursively()
    }

    private fun answer(bytes: ByteArray) = MockResponse.Builder().body(Buffer().write(bytes))

    private fun redirect(to: String, status: Int = 302) = gitHub.enqueue(MockResponse.Builder().code(status).addHeader("Location", to).build())

    private fun load(release: Release = this.release, file: File = this.file) = download.download(release, file) {}

    private fun assertFails(expected: Download) {
        assertEquals(expected, load())
        assertFalse(file.exists(), "$expected")
    }

    @Test
    fun `the file comes from the address of the release, through one more host, without anything about the user`() {
        redirect(files.url("/asset?signature=1").toString())
        files.enqueue(answer(bytes).build())
        val progress = ArrayList<Long>()
        assertEquals(Download.DONE, download.download(release, file) { progress += it })
        assertContentEquals(bytes, file.readBytes())
        assertEquals(bytes.size.toLong(), progress.last())
        assertEquals(progress.sorted(), progress)
        val first = gitHub.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/artemiuss/notes-android/releases/download/v0.4.0/notes-0.4.0.apk", first.target)
        for (request in listOf(first, files.takeRequest(5, TimeUnit.SECONDS)!!)) {
            assertEquals("GET", request.method)
            assertEquals(setOf("host", "connection", "user-agent", "accept", "accept-encoding"), request.headers.toMultimap().keys)
            assertEquals("notes-android", request.headers["User-Agent"])
        }
    }

    @Test
    fun `other hosts are not asked`() {
        redirect(stranger.url("/evil.apk").toString())
        assertFails(Download.UNREADABLE)
        assertEquals(0, stranger.requestCount)
        for (location in listOf("ftp://example.com/x", "file:///etc/passwd", "")) {
            redirect(location)
            assertFails(if (location == "") Download.UNREACHABLE else Download.UNREADABLE)
        }
    }

    @Test
    fun `in the app, only two hosts of GitHub are allowed, and only over TLS`() {
        val isAllowed = ApkDownload::class.java.getDeclaredField("isAllowed").apply { isAccessible = true }.get(ApkDownload())
        @Suppress("UNCHECKED_CAST")
        fun allowed(url: String) = (isAllowed as (okhttp3.HttpUrl) -> Boolean)(url.toHttpUrl())
        assertTrue(allowed("https://github.com/x"))
        assertTrue(allowed("https://release-assets.githubusercontent.com/x?sig=1"))
        val others = listOf(
            "http://github.com/x", "https://github.com:8443/x", "https://github.com.example.com/x", "https://evil-github.com/x",
            "https://raw.githubusercontent.com/x", "https://user@example.com/github.com", "https://api.github.com/x",
        )
        for (url in others) assertFalse(allowed(url), url)
    }

    @Test
    fun `redirects come to an end`() {
        repeat(10) { redirect("/again") }
        assertFails(Download.UNREADABLE)
        assertEquals(4, gitHub.requestCount)
    }

    @Test
    fun `a file with another size or checksum is deleted`() {
        val changed = bytes.copyOf().also { it[1000]++ }
        for (wrong in listOf(changed, bytes.copyOf(bytes.size - 1), bytes + 0, ByteArray(0))) {
            gitHub.enqueue(answer(wrong).build())
            assertFails(Download.WRONG_FILE)
            gitHub.enqueue(MockResponse.Builder().chunkedBody(Buffer().write(wrong), 10_000).build())   // of unknown length
            assertFails(Download.WRONG_FILE)
        }
    }

    @Test
    fun `an endless answer is cut off`() {
        gitHub.enqueue(MockResponse.Builder().chunkedBody(Buffer().write(ByteArray(20_000_000)), 100_000).build())
        var most = 0L
        assertEquals(Download.WRONG_FILE, download.download(release, file) { most = it })
        assertTrue(most <= bytes.size)
        assertFalse(file.exists())
    }

    @Test
    fun `a lost connection leaves no file, and another attempt works`() {
        gitHub.enqueue(answer(bytes).onResponseBody(SocketEffect.CloseSocket()).build())
        assertFails(Download.UNREACHABLE)
        for (status in listOf(408, 429, 500, 503)) {
            gitHub.enqueue(MockResponse(code = status))
            assertFails(Download.UNREACHABLE)
        }
        gitHub.enqueue(MockResponse(code = 404))
        assertFails(Download.UNREADABLE)
        gitHub.enqueue(answer(bytes).build())
        assertEquals(Download.DONE, load())
        assertContentEquals(bytes, file.readBytes())
    }

    @Test
    fun `a file that cannot be written is not a lost connection`() {
        gitHub.enqueue(answer(bytes).build())
        assertEquals(Download.NOT_STORED, load(file = directory.resolve("missing/update.apk")))
    }

    @Test
    fun `an exception from the progress ends the download and leaves no file`() {
        gitHub.enqueue(answer(bytes).build())
        assertFailsWith<IllegalStateException> { download.download(release, file) { error("cancelled") } }
        assertFalse(file.exists())
    }

    @Test
    fun `a release without a proper file has none`() {
        val sha256 = "0".repeat(64)
        assertNull(Release.of("v0.4.0", 0, sha256))
        assertNull(Release.of("v0.4.0", 50_000_001, sha256))
        assertNull(Release.of("v0.4.0", 1, "0".repeat(63)))
        assertNull(Release.of("v0.4.0", 1, "A".repeat(64)))
        assertNull(Release.of("0.4.0/..", 1, sha256))
        assertNotNull(Release.of("v0.4.0", 50_000_000, sha256))
    }
}
