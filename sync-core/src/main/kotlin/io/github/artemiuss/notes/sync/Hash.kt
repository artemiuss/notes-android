package io.github.artemiuss.notes.sync

import java.security.MessageDigest

/** MD5 is used only because Drive reports it. It identifies texts and does not protect against forgery. */
public fun textHash(bytes: ByteArray): TextHash =
    MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
