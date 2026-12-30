package io.github.artemiuss.notes.google

import io.github.artemiuss.notes.drive.AccessTokens
import java.io.IOException

/**
 * Access tokens for [account]. Works without an open screen, so also in the background.
 *
 * Google Play services keep the tokens and replace expired ones. Nothing is kept here.
 *
 * @param account the account the user signed in with. Without one no token is requested, because Google would then
 * choose an account itself.
 */
class GoogleTokens(
    private val authorization: GoogleAuthorization,
    private val account: () -> String?,
) : AccessTokens {
    override fun current(): String? = account()?.let(::token)

    override fun renew(rejected: String): String? {
        val account = account() ?: return null
        authorization.clearToken(rejected)
        val token = token(account)
        if (token == rejected) throw IOException("Google returned the rejected token again")
        return token
    }

    private fun token(account: String): String? = (authorization.request(account) as? Access.Granted)?.token
}

/** A token that has just been received and may belong to any account. It is not renewed. */
class SingleToken(private val token: String) : AccessTokens {
    override fun current(): String = token

    override fun renew(rejected: String): String? = null
}
