package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.DriveException
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer

/** A [GoogleDrive] that talks to a server on this computer. Pauses are recorded instead of waited for. */
abstract class ServerTest {
    /** A request that no response was prepared for gets a 599, so a needless repeat cannot block a test. */
    protected val server = MockWebServer().apply {
        dispatcher = QueueDispatcher().apply { setFailFast(MockResponse(code = 599)) }
    }
    protected val pauses = ArrayList<Long>()
    protected val tokens = FakeTokens("token-1", "token-2", "token-3")
    protected lateinit var drive: GoogleDrive

    @BeforeTest
    fun startServer() {
        server.start()
        drive = GoogleDrive(OkHttpClient(), tokens, server.url("/").toString()) { pauses += it }
    }

    @AfterTest
    fun stopServer() = server.close()

    protected fun answer(body: String, status: Int = 200, vararg headers: Pair<String, String>) =
        answer(body.toByteArray(), status, *headers)

    protected fun answer(body: ByteArray, status: Int = 200, vararg headers: Pair<String, String>) {
        val response = MockResponse.Builder().code(status).body(Buffer().write(body))
        headers.forEach { (name, value) -> response.addHeader(name, value) }
        server.enqueue(response.build())
    }

    /** An error in the format of the Drive API. */
    protected fun refuse(status: Int, reason: String, vararg headers: Pair<String, String>) = answer(
        """{"error":{"code":$status,"message":"$SECRET_NAME","errors":[{"domain":"global","reason":"$reason"}]}}""",
        status,
        *headers,
    )

    /** The server receives the whole request and closes the connection without an answer. */
    protected fun loseResponse() =
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())

    protected fun request(): RecordedRequest = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "No request" }

    protected fun assertNoMoreRequests() = assertNull(server.takeRequest(50, TimeUnit.MILLISECONDS))

    protected fun fails(action: () -> Unit): DriveException = assertFailsWith<DriveException> { action() }

    protected companion object {
        const val SECRET_NAME = "My secret note.md"
        const val MD5 = "0123456789abcdef0123456789abcdef"

        fun fileJson(
            id: String = "file-1",
            name: String = "Note.md",
            md5: String? = MD5,
            trashed: Boolean = false,
            explicitlyTrashed: Boolean = trashed,
        ): String {
            val text = md5?.let { ""","md5Checksum":"$it","headRevisionId":"rev-1"""" }.orEmpty()
            return """{"id":"$id","name":"$name","trashed":$trashed,"explicitlyTrashed":$explicitlyTrashed,""" +
                """"parents":["folder-1"]$text}"""
        }
    }
}

/** Hands out the given tokens one after another. After the last one, the user would have to sign in. */
class FakeTokens(private vararg val values: String) : AccessTokens {
    private var index = 0
    val rejected = ArrayList<String>()

    override fun current(): String? = values.getOrNull(index)

    override fun renew(rejected: String): String? {
        this.rejected += rejected
        index++
        return current()
    }
}
