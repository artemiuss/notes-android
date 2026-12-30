package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.DriveException
import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.Response

/** What a request is about. This decides whether a refusal can concern other files as well. */
internal enum class Subject { FILE, NEW_FILE, FOLDER }

/**
 * Why a request did not succeed: an error response, or no response at all.
 *
 * Reasons: https://developers.google.com/workspace/drive/api/guides/handle-errors
 */
internal class Failure private constructor(
    /** Null if there was no complete response. */
    val status: Int?,
    val reasons: Set<String>,
    /** The pause that Drive asked for. */
    val retryAfterMillis: Long?,
    private val cause: IOException?,
) {
    constructor(cause: IOException) : this(null, emptySet(), null, cause)

    constructor(response: Response) : this(response.code, reasons(response), retryAfter(response), null)

    /** Too many requests. Drive refused this one without carrying it out. */
    val rateLimited = status == 429 || status == 403 && reasons.any { it in RATE_LIMIT }

    /** The same request may succeed later. */
    val temporary = rateLimited || status == null || status == 408 || status >= 500

    private val signInNeeded = status == 401 || status == 403 && reasons.any { it in MISSING_SCOPE }

    /**
     * An unknown refusal counts as being about this file. If it concerned everything, the requests for the folder, with
     * which every run starts, would be refused too and would stop the run. The opposite mistake would let a few files
     * stop the sync of all others in every run.
     */
    private fun onlyThisFile(subject: Subject) = when {
        subject == Subject.FOLDER || temporary || signInNeeded -> false
        status !in 400..499 || status == PROXY_SIGN_IN || reasons.any { it in CONCERNS_ALL } -> false
        else -> subject == Subject.FILE || status != 404   // for a new file, 404 means that the folder is gone
    }

    /** The message may end up in the activity log, so it has nothing from the response except the reasons. */
    fun exception(subject: Subject) = DriveException(
        if (cause != null) "No answer from Drive: ${cause.javaClass.simpleName}"
        else "Drive refused the request: ${(listOf(status) + reasons).joinToString(" ")}",
        onlyThisFile(subject),
        signInNeeded,
        cause,
    )

    private companion object {
        const val PROXY_SIGN_IN = 407

        /** Drive answers with the first two. The others are the same condition in Google's newer error format. */
        val RATE_LIMIT =
            setOf("rateLimitExceeded", "userRateLimitExceeded", "RATE_LIMIT_EXCEEDED", "RESOURCE_EXHAUSTED")

        /** The user did not grant access to Drive. Not to be confused with insufficientFilePermissions. */
        val MISSING_SCOPE = setOf("insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT")

        val CONCERNS_ALL = setOf(
            "storageQuotaExceeded", "dailyLimitExceeded", "quotaExceeded", "accessNotConfigured", "SERVICE_DISABLED",
            "domainPolicy", "activeItemCreationLimitExceeded", "numChildrenInNonRootLimitExceeded",
        )

        const val MAX_ERROR_BYTES = 64L * 1024

        /** Anything else would not be a reason and could carry a name into a message. */
        val REASON = Regex("[A-Za-z_]{1,60}")

        fun reasons(response: Response): Set<String> {
            val source = response.body.source()
            source.request(MAX_ERROR_BYTES)
            val bytes = source.buffer.readByteArray(minOf(source.buffer.size, MAX_ERROR_BYTES))
            val error = parseJson(bytes)?.get("error") as? JsonObject ?: return emptySet()
            return listOf("errors", "details").flatMap { error[it] as? JsonArray ?: emptyList() }
                .mapNotNull { (it as? JsonObject)?.text("reason") }
                .plus(listOfNotNull(error.text("status")))
                .filterTo(LinkedHashSet()) { REASON.matches(it) }
        }

        fun retryAfter(response: Response): Long? {
            val seconds = response.header("Retry-After")?.trim()?.toLongOrNull()
            if (seconds != null) return seconds.coerceIn(0, 24 * 60 * 60) * 1000
            val until = response.headers.getDate("Retry-After") ?: return null
            // Measured by the clock of the server, because the one on the phone may be wrong.
            val now = response.headers.getDate("Date")?.time ?: System.currentTimeMillis()
            return (until.time - now).coerceAtLeast(0)
        }
    }
}
