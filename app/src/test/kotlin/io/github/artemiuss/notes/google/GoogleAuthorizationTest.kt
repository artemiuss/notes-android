package io.github.artemiuss.notes.google

import android.content.Intent
import android.os.Bundle
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.lang.reflect.Proxy
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What is sent to Play services and how their answers are read. What they really do can only be seen on a phone. */
@RunWith(RobolectricTestRunner::class)
class GoogleAuthorizationTest {
    private val sent = ArrayList<Any?>()
    private var answer: () -> Any? = { error("no answer prepared") }
    private val client = Proxy.newProxyInstance(
        AuthorizationClient::class.java.classLoader,
        arrayOf(AuthorizationClient::class.java),
    ) { _, _, arguments ->
        sent += arguments.single()
        answer()
    } as AuthorizationClient
    private val authorization = PlayServicesAuthorization(client)

    private fun <T> offMainThread(block: () -> T): T = runBlocking { withContext(Dispatchers.IO) { block() } }

    private fun failed(status: Int): Task<Any> =
        Tasks.forException(ApiException(Status(status, "someone@example.com")))

    private fun result(token: String?, screen: Boolean = false) =
        AuthorizationResult(null, token, null, emptyList(), null, if (screen) pendingIntent() else null, Bundle.EMPTY)

    @Test
    fun `a known account is fixed`() {
        answer = { Tasks.forResult(result("token")) }
        val access = offMainThread { authorization.request("one@example.com") }
        assertEquals("token", assertIs<Access.Granted>(access).token)
        assertFalse("token" in access.toString())
        val request = sent.single() as AuthorizationRequest
        assertEquals("one@example.com", request.account!!.name)
        assertEquals("com.google", request.account!!.type)
        assertEquals(AuthorizationRequest.Prompt.NOT_SET, request.prompt)
        assertEquals(listOf("https://www.googleapis.com/auth/drive"), request.requestedScopes.map { it.scopeUri })
        assertFalse(request.isOfflineAccessRequested)
    }

    @Test
    fun `without a known account the user is asked`() {
        answer = { Tasks.forResult(result(null, screen = true)) }
        assertIs<Access.Needed>(offMainThread { authorization.request(null) })
        val request = sent.single() as AuthorizationRequest
        assertNull(request.account)
        assertEquals(AuthorizationRequest.Prompt.SELECT_ACCOUNT, request.prompt)
    }

    @Test
    fun `problems with the account are told apart from other failures`() {
        for (status in listOf(4, 5, 6)) {
            answer = { failed(status) }
            assertSame(Access.Unavailable, offMainThread { authorization.request("one@example.com") })
        }
        for (status in listOf(7, 8, 10, 13, 17)) {
            answer = { failed(status) }
            val e = assertFailsWith<IOException> { offMainThread { authorization.request("one@example.com") } }
            assertFalse("example.com" in e.stackTraceToString())
        }
        answer = { Tasks.forResult(result(null)) }
        assertFailsWith<IOException> { offMainThread { authorization.request("one@example.com") } }
    }

    @Test
    fun `clearToken names the token`() {
        answer = { Tasks.forResult(null) }
        offMainThread { authorization.clearToken("token") }
        assertEquals("token", (sent.single() as ClearTokenRequest).token)
        answer = { failed(CommonStatusCodes.NETWORK_ERROR) }
        assertFailsWith<IOException> { offMainThread { authorization.clearToken("token") } }
    }

    @Test
    fun `a cancelled screen is not an error`() {
        answer = { result("token") }
        assertEquals("token", authorization.result(Intent()))
        answer = { throw ApiException(Status(CommonStatusCodes.CANCELED)) }
        assertNull(authorization.result(Intent()))
        answer = { throw ApiException(Status(CommonStatusCodes.DEVELOPER_ERROR)) }
        assertEquals("Google Play services: status 10", assertFailsWith<GoogleException> {
            authorization.result(Intent())
        }.message)
    }

    @Test
    fun `waiting for Google ends`() {
        val never = TaskCompletionSource<String>().task
        assertFailsWith<IOException> { offMainThread { await(never, seconds = 0) } }
        assertFailsWith<IOException> {
            offMainThread { await(Tasks.forException<String>(IllegalStateException("one@example.com"))) }
        }

        assertFailsWith<IOException> { offMainThread { await(Tasks.forCanceled<String>()) } }

        var interrupted = false
        val waiting = thread {
            assertFailsWith<IOException> { await(never) }
            interrupted = Thread.currentThread().isInterrupted
        }
        waiting.interrupt()
        waiting.join()
        assertTrue(interrupted)
    }
}
