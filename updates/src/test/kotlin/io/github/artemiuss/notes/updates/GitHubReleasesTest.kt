package io.github.artemiuss.notes.updates

import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.SocketEffect
import okhttp3.Headers.Companion.headersOf

class GitHubReleasesTest {
    /** A request that no response was prepared for gets a 599, so a needless repeat cannot block a test. */
    private val server = MockWebServer().apply {
        dispatcher = QueueDispatcher().apply { setFailFast(MockResponse(code = 599)) }
    }
    private lateinit var releases: GitHubReleases

    @BeforeTest
    fun start() {
        server.start()
        releases = GitHubReleases(server.url("/").toString())
    }

    @AfterTest
    fun stop() = server.close()

    private fun answer(body: String, status: Int = 200, vararg headers: String) =
        server.enqueue(MockResponse(code = status, headers = headersOf(*headers), body = body))

    /** The fields around the ones that are read are like those in the documentation of the API. */
    private fun release(tag: String, more: String = """"draft":false,"prerelease":false""") = """
        {"url":"https://api.github.com/repos/octocat/Hello-World/releases/1","html_url":"https://example.com/evil",
        "id":1,"tag_name":"$tag","name":"$tag",$more,"author":{"login":"octocat"},"assets":[],"body":"Text"}
    """.trimIndent()

    private fun check(installed: String = "0.3.3") = releases.check(installed)

    private fun newer(tag: String) = Check.Newer(assertNotNull(Release.of(tag)))

    @Test
    fun `only a newer version is reported, with a page that does not depend on the answer`() {
        answer(release("v0.4.0"))
        val found = check() as Check.Newer
        assertEquals("0.4.0", found.release.version)
        assertEquals("https://github.com/artemiuss/notes-android/releases/tag/v0.4.0", found.release.page)
        for ((tag, installed) in listOf("v0.10.0" to "0.9.1", "v0.4.0" to "0.4.0-rc.1", "v1.0" to "0.99.99")) {
            answer(release(tag))
            assertEquals(newer(tag), check(installed))
        }
        for ((tag, installed) in listOf("v0.3.3" to "0.3.3", "v0.3.3" to "0.4.0", "v0.4" to "0.4.0", "v0.9.0" to "0.10.0")) {
            answer(release(tag))
            assertEquals(Check.UpToDate, check(installed), "$tag $installed")
        }
    }

    @Test
    fun `an update needs exactly one uploaded file with the expected name, a size and a checksum`() {
        val sha256 = "ab".repeat(32)
        fun asset(name: String = "notes-0.4.0.apk", state: String = "uploaded", size: String = "5572229", digest: String = """"sha256:$sha256"""") =
            """{"name":"$name","state":"$state","size":$size,"digest":$digest,"browser_download_url":"https://example.com/evil.apk"}"""

        fun apk(assets: String): Apk? {
            answer(release("v0.4.0", """"draft":false,"assets":$assets""").replace(""""assets":[],""", ""))
            return (check() as Check.Newer).release.apk
        }
        val apk = assertNotNull(apk("[${asset("notes-0.4.0.apk.sha256")},${asset()}]"))
        assertEquals(listOf("notes-0.4.0.apk", 5572229L, sha256), listOf(apk.name, apk.size, apk.sha256))
        val others = listOf(
            "[]", "null", "{}", "[1]", "[${asset()},${asset()}]", "[${asset(name = "notes-0.3.0.apk")}]", "[${asset(state = "starter")}]",
            "[${asset(size = "0")}]", "[${asset(size = "99999999999")}]", "[${asset(size = "null")}]", "[${asset(digest = "null")}]",
            "[${asset(digest = """"sha512:$sha256"""")}]", "[${asset(digest = """"$sha256"""")}]", "[${asset(digest = """"sha256:"""")}]",
        )
        for (assets in others) assertNull(apk(assets), assets)
    }

    @Test
    fun `a pre-release or a draft is not offered`() {
        answer(release("v0.4.0", """"draft":false,"prerelease":true"""))
        assertEquals(Check.UpToDate, check())
        answer(release("v0.4.0", """"draft":true,"prerelease":false"""))
        assertEquals(Check.UpToDate, check())
        answer(release("v0.4.0-rc.1"))
        assertEquals(Check.UpToDate, check())
    }

    @Test
    fun `the request is the same for everybody and has nothing about the user`() {
        // What an earlier answer sets must not come back.
        answer(release("v0.4.0"), 200, "Set-Cookie", "id=1; Path=/", "ETag", "\"tag\"", "Last-Modified", "Tue, 29 Dec 2026 12:00:00 GMT")
        answer(release("v0.4.0"))
        for (installed in listOf("0.3.3", "0.1.0")) {
            check(installed)
            val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("GET", request.method)
            assertEquals("/repos/artemiuss/notes-android/releases/latest", request.target)
            assertEquals(0, request.bodySize)
            val headers = request.headers.toMultimap() - "host"
            assertEquals(
                mapOf(
                    "user-agent" to listOf("notes-android"),
                    "accept" to listOf("application/vnd.github+json"),
                    "accept-encoding" to listOf("gzip"),
                    "connection" to listOf("Keep-Alive"),
                ),
                headers,
            )
        }
    }

    @Test
    fun `only the API of GitHub is asked, over TLS`() {
        assertEquals("https://api.github.com/repos/artemiuss/notes-android/releases/latest", GitHubReleases().url.toString())
    }

    @Test
    fun `this module cannot reach the Drive client, its tokens or the notes`() {
        for (name in listOf("drive.AccessTokens", "drive.GoogleDrive", "google.GoogleTokens", "sync.Notes")) {
            assertFailsWith<ClassNotFoundException>(name) { Class.forName("io.github.artemiuss.notes.$name") }
        }
    }

    @Test
    fun `nothing is sent to another address, and nothing is sent twice`() {
        var sent = 0
        fun once(expected: Check) {
            assertEquals(expected, check())
            assertEquals(++sent, server.requestCount)
        }
        for (status in listOf(301, 302, 307, 308)) {
            answer("", status, "Location", "/elsewhere")
            once(Check.Unreadable)
        }
        answer("", 401, "WWW-Authenticate", "Basic realm=\"x\"")
        once(Check.Unreadable)
        answer("", 407, "Proxy-Authenticate", "Basic realm=\"x\"")
        once(Check.Unreachable)   // the answer of a proxy, not of GitHub
        answer("", 408)
        once(Check.Unreachable)
        answer("", 503)
        once(Check.Unreachable)
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        once(Check.Unreachable)
    }

    @Test
    fun `without a connection GitHub is unreachable`() {
        server.close()
        assertEquals(Check.Unreachable, check())
    }

    @Test
    fun `an answer that breaks off is no answer`() {
        server.enqueue(MockResponse.Builder().body(release("v0.4.0") + " ".repeat(100_000)).onResponseBody(SocketEffect.CloseSocket()).build())
        assertEquals(Check.Unreachable, check())
    }

    @Test
    fun `a rate limit is recognized`() {
        answer("""{"message":"API rate limit exceeded"}""", 403, "x-ratelimit-remaining", "0")
        assertEquals(Check.Limited, check())
        answer("""{"message":"You have exceeded a secondary rate limit"}""", 403, "Retry-After", "60")
        assertEquals(Check.Limited, check())
        answer("", 429)
        assertEquals(Check.Limited, check())
        answer("Request forbidden by administrative rules", 403, "x-ratelimit-remaining", "59")
        assertEquals(Check.Unreadable, check())
    }

    @Test
    fun `a changed answer is not understood instead of guessed`() {
        val answers = listOf(
            "", "<html>", "[]", "null", "{}", """{"tag_name":null}""", """{"tag_name":4}""", """{"tag_name":0.4}""",
            """{"tag_name":{"name":"v0.4.0"}}""", release("latest"), release("v0.4.0/../../../evil"), release("release-0.4.0"),
            release("v0.4.0").dropLast(1), " ".repeat(2_000_001),
        )
        for (body in answers) {
            answer(body)
            assertEquals(Check.Unreadable, check(), body.take(100))
        }
        answer("""{"message":"Not Found"}""", 404)
        assertEquals(Check.Unreadable, check())
        answer("""{"tag_name":"v0.4.0"}""")
        assertEquals(newer("v0.4.0"), check(), "the other fields are not needed")
        answer(release("v0.4.0"))
        assertEquals(Check.Unreadable, check("unknown"), "nothing to compare with")
    }
}
