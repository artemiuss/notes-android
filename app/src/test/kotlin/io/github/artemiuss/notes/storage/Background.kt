package io.github.artemiuss.notes.storage

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Robolectric runs tests on the main thread, where the database refuses to work, as on a phone. */
internal fun <T> background(block: () -> T): T {
    val result = CompletableFuture<T>()
    thread {
        try {
            result.complete(block())
        } catch (e: Throwable) {
            result.completeExceptionally(e)
        }
    }
    try {
        return result.get(60, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        throw e.cause!!
    }
}
