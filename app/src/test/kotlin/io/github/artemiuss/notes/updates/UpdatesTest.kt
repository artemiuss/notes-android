package io.github.artemiuss.notes.updates

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.github.artemiuss.notes.RealAppTest
import io.github.artemiuss.notes.drive.AccessTokens
import io.github.artemiuss.notes.drive.GoogleDrive
import io.github.artemiuss.notes.ui.MemoryPreferences
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val HOUR = 60L * 60 * 1000
private const val DAY = 24 * HOUR

@RunWith(RobolectricTestRunner::class)
class UpdatesTest {
    private val asked = ArrayList<String>()
    private var answer: Check = Check.UpToDate
    private var daily = true
    private var now = 100 * DAY
    private val release = assertNotNull(Release.of("v0.4.0"))

    private fun updates(
        store: DataStore<Preferences> = MemoryPreferences(),
        installed: String = "0.3.3",
        source: UpdateSource = UpdateSource.GITHUB,
    ) = Updates(
        installed, source, { asked += it; answer }, { daily }, store,
        CoroutineScope(Dispatchers.Unconfined + Job()), Dispatchers.Unconfined, { now },
    )

    private fun Updates.shown() = runBlocking { notice.first() }

    @Test
    fun `without the switch nothing is asked, however often the app is opened`() {
        daily = false
        val updates = updates()
        repeat(100) {
            updates.appOpened()
            now += DAY
        }
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `with the switch GitHub is asked once a day, also after a restart`() {
        val store = MemoryPreferences()
        repeat(3) { updates(store).appOpened() }
        val updates = updates(store)
        repeat(23) {
            now += HOUR
            updates.appOpened()
        }
        assertEquals(1, asked.size)
        now += HOUR
        repeat(3) { updates.appOpened() }
        assertEquals(2, asked.size)
        now -= 50 * DAY   // the clock was wrong and has been set back
        repeat(3) { updates.appOpened() }
        assertEquals(3, asked.size)
    }

    @Test
    fun `an answer that is no help counts, a missing connection does not`() {
        val updates = updates()
        answer = Check.Unreachable
        repeat(2) { updates.appOpened() }
        assertEquals(2, asked.size)
        answer = Check.Limited
        repeat(3) { updates.appOpened() }
        assertEquals(3, asked.size)
        assertNull(updates.shown())
    }

    @Test
    fun `a new version is announced until the user reacts, and never again`() {
        val store = MemoryPreferences()
        answer = Check.Newer(release)
        updates(store).appOpened()
        assertEquals(release, updates(store).shown())
        runBlocking { updates(store).seen(release) }
        assertNull(updates(store).shown())
        now += DAY
        updates(store).appOpened()
        assertNull(updates(store).shown())

        val next = assertNotNull(Release.of("v0.5.0"))
        answer = Check.Newer(next)
        now += DAY
        updates(store).appOpened()
        assertEquals(next, updates(store).shown())
        assertNull(updates(store, installed = "0.5.0").shown(), "installed in the meantime")
        answer = Check.UpToDate
        now += DAY
        updates(store).appOpened()
        assertNull(updates(store).shown(), "withdrawn")
    }

    @Test
    fun `the button works without the switch and leaves no notice`() = runBlocking {
        daily = false
        val updates = updates()
        answer = Check.Newer(release)
        assertEquals(answer, updates.check())
        assertEquals(answer, updates.check())
        assertEquals(listOf("0.3.3", "0.3.3"), asked)
        assertNull(updates.shown())
    }

    @Test
    fun `a build that GitHub cannot update never asks`() {
        for (source in listOf(UpdateSource.OWNER, UpdateSource.STORE)) {
            val updates = updates(source = source)
            updates.appOpened()
            assertFailsWith<IllegalArgumentException> { runBlocking { updates.check() } }
            assertEquals(emptyList(), asked)
            assertNull(updates.shown())
        }
    }

    @Test
    fun `a store that does not work does not lead to more requests`() {
        val unreadable = object : DataStore<Preferences> {
            override val data = flow<Preferences> { throw IOException("read error") }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = throw IOException("write error")
        }
        val updates = updates(unreadable)
        updates.appOpened()
        assertEquals(0, asked.size)
        assertNull(updates.shown())
        val full = object : DataStore<Preferences> by MemoryPreferences() {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = throw IOException("write error")
        }
        val other = updates(full)
        repeat(5) { other.appOpened() }
        assertEquals(1, asked.size)
    }

    /** The module for GitHub cannot see the token at all, see GitHubReleasesTest. This is the same from the outside. */
    @Test
    fun `the token goes to Google and not to GitHub`() {
        val token = "the-secret-token"
        val tokens = object : AccessTokens {
            override fun current() = token
            override fun renew(rejected: String) = token
        }
        val google = MockWebServer()
        val gitHub = MockWebServer()
        google.start()
        gitHub.start()
        try {
            val drive = GoogleDrive(OkHttpClient(), tokens, google.url("/").toString())
            val releases = GitHubReleases::class.java.getDeclaredConstructor(String::class.java)
                .newInstance(gitHub.url("/").toString())
            repeat(2) {
                google.enqueue(MockResponse(body = """{"user":{"emailAddress":"anna@example.com"}}"""))
                gitHub.enqueue(MockResponse(code = 401))
                drive.accountEmail()
                releases.check("0.3.3")
                assertEquals("Bearer $token", google.takeRequest(5, TimeUnit.SECONDS)!!.headers["Authorization"])
                val request = gitHub.takeRequest(5, TimeUnit.SECONDS)!!
                assertNull(request.headers["Authorization"])
                val everything = "${request.requestLine}\n${request.headers}\n${request.body?.utf8()}"
                for (private in listOf(token, "anna", "0.3.3")) assertFalse(private in everything, everything)
            }
        } finally {
            google.close()
            gitHub.close()
        }
    }
}

/** The real app, with its default settings. */
@RunWith(RobolectricTestRunner::class)
class RealUpdatesTest : RealAppTest() {
    @Test
    fun `opening the app stores no check, and only the public build knows GitHub`() {
        if (app.packageName != RELEASED_APP) assertEquals(UpdateSource.OWNER, app.updates.source)
        else assertEquals(if (SELF_UPDATE) UpdateSource.GITHUB else UpdateSource.STORE, app.updates.source)
        assertEquals(app.updates.source == UpdateSource.GITHUB, app.installer != null)
        close(start())
        // Not with runBlocking: the store may be waiting for the main thread, on which this test runs.
        val notices = ConcurrentLinkedQueue<String>()
        app.appScope.launch { notices += "${app.updates.notice.first()}" }
        waitUntil { notices.isNotEmpty() }
        assertEquals(listOf("null"), notices.toList())
        assertFalse(app.filesDir.resolve("datastore/updates.preferences_pb").exists())
    }
}
