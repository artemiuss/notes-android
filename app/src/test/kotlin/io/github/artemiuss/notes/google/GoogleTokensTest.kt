package io.github.artemiuss.notes.google

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GoogleTokensTest {
    private val google = FakeGoogle().apply { agreed += accounts }
    private var account: String? = "one@example.com"
    private val tokens = GoogleTokens(google) { account }

    @Test
    fun `a token is requested for the saved account`() {
        assertEquals("one@example.com 1", tokens.current())
        assertEquals(listOf<String?>("one@example.com"), google.asked)
    }

    @Test
    fun `without an account Google is not asked`() {
        account = null
        assertNull(tokens.current())
        assertNull(tokens.renew("old"))
        assertEquals(emptyList(), google.asked)
        assertEquals(emptyList(), google.cleared)
    }

    @Test
    fun `a rejected token is cleared before a new one is requested`() {
        val rejected = tokens.current()!!
        assertEquals("one@example.com 2", tokens.renew(rejected))
        assertEquals(listOf(rejected), google.cleared)
    }

    @Test
    fun `the rejected token is never returned again`() {
        val stubborn = object : GoogleAuthorization by google {
            override fun clearToken(token: String) = Unit
        }
        val tokens = GoogleTokens(stubborn) { account }
        assertFailsWith<IOException> { tokens.renew(tokens.current()!!) }
    }

    @Test
    fun `sign-in is needed if a screen would have to be shown or the account is gone`() {
        google.agreed -= "one@example.com"
        assertNull(tokens.current())
        assertNull(tokens.renew("old"))
        google.accounts -= "one@example.com"
        assertNull(tokens.current())
    }

    @Test
    fun `without a connection sign-in is not needed`() {
        google.offline = true
        assertFailsWith<IOException> { tokens.current() }
        assertFailsWith<IOException> { tokens.renew("old") }
    }
}
