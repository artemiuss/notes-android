package io.github.artemiuss.notes.drive

import java.io.IOException

/** Where the OAuth access tokens come from. Both methods may block, for example to ask Google for a new token. */
public interface AccessTokens {
    /** A token to use now, or null if the user has to sign in. Throws if it cannot be had at the moment. */
    @Throws(IOException::class)
    public fun current(): String?

    /** Drive refused the token [rejected]. Returns a different one, or null if the user has to sign in. */
    @Throws(IOException::class)
    public fun renew(rejected: String): String?
}
