package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.DriveException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import okhttp3.Authenticator
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/** After which failures a request is sent again. A rejected token is always replaced once. */
internal enum class Repeat {
    /** For reads: after every temporary failure. */
    TEMPORARY,

    /** Only when Drive certainly did not carry the request out. */
    RATE_LIMITED,

    NEVER,
}

/** Sends requests one after another, with a token, pauses and repeats. */
internal class Requests(client: OkHttpClient, private val tokens: AccessTokens, private val pause: (Long) -> Unit) {
    /**
     * OkHttp must not send anything again by itself, nor answer from a cache. [OneShotBody] covers the cases that these
     * settings do not. Drive does not document redirects, so a redirect is an error.
     */
    private val client = client.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .cache(null)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(2, TimeUnit.MINUTES)
        .build()

    fun <T : Any> send(request: Request, repeat: Repeat, subject: Subject, read: (Response) -> T): T =
        sendOrNull(request, repeat, subject, { false }, read)!!

    /** Returns null after a failure for which [isNull] is true. */
    fun <T : Any> sendOrNull(
        request: Request,
        repeat: Repeat,
        subject: Subject,
        isNull: (Failure) -> Boolean,
        read: (Response) -> T,
    ): T? {
        var token = token { current() }
        var renewed = false
        var failures = 0
        while (true) {
            val failure = attempt(request, token) { return read(it) }
            if (isNull(failure)) return null
            // A 401 means that the request has not been applied (RFC 9110, 15.5.2), so a change can be repeated too.
            if (failure.status == 401 && !renewed) {
                val rejected = token
                token = token { renew(rejected) }
                renewed = true
                continue
            }
            val again = when (repeat) {
                Repeat.TEMPORARY -> failure.temporary
                Repeat.RATE_LIMITED -> failure.rateLimited
                Repeat.NEVER -> false
            }
            val asked = failure.retryAfterMillis ?: 0
            if (!again || ++failures == ATTEMPTS || asked > MAX_RETRY_AFTER) throw failure.exception(subject)
            sleep(maxOf(asked, backoff(failures - 1)))
        }
    }

    /** [onSuccess] leaves this function, unless the response breaks off while it is being read. */
    private inline fun attempt(request: Request, token: String, onSuccess: (Response) -> Nothing): Failure = try {
        val signed = request.newBuilder().header("Authorization", "Bearer $token").build()
        client.newCall(signed).execute().use { if (it.isSuccessful) onSuccess(it) else Failure(it) }
    } catch (e: IOException) {
        Failure(e)
    }

    private inline fun token(get: AccessTokens.() -> String?): String {
        val token = try {
            tokens.get()
        } catch (e: IOException) {
            throw DriveException("No access token: ${e.javaClass.simpleName}", cause = e)
        }
        // A token with other characters could not be sent in a header.
        return token?.takeIf { it.isNotEmpty() && it.all { c -> c in '!'..'~' } }
            ?: throw DriveException("Sign-in is needed", signInNeeded = true)
    }

    private fun sleep(millis: Long) = try {
        pause(millis)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw DriveException("Interrupted", cause = e)
    }

    private companion object {
        const val ATTEMPTS = 5
        const val MAX_BACKOFF = 32_000L
        const val MAX_RETRY_AFTER = 60_000L

        /** The formula from https://developers.google.com/workspace/drive/api/guides/limits */
        fun backoff(n: Int): Long = minOf((1000L shl n) + Random.nextLong(1001), MAX_BACKOFF)
    }
}

/**
 * OkHttp sends such a body at most once. Without this it would repeat a change after a 503 with `Retry-After: 0`,
 * whatever its settings are.
 */
internal class OneShotBody(private val body: RequestBody) : RequestBody() {
    override fun contentType(): MediaType? = body.contentType()

    override fun contentLength(): Long = body.contentLength()

    override fun writeTo(sink: BufferedSink): Unit = body.writeTo(sink)

    override fun isOneShot(): Boolean = true
}

/** The whole body, or null if it is longer than [limit]. No more than that is ever kept in memory. */
internal fun Response.bytes(limit: Long): ByteArray? {
    if (body.contentLength() > limit) return null
    val source = body.source()
    return if (source.request(limit + 1)) null else source.readByteArray()
}
