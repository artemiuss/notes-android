package io.github.artemiuss.notes.google

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Google's answer to a request for access to Drive. */
sealed interface Access {
    /** Not a data class, so that the token cannot get into a log by accident. */
    class Granted(val token: String) : Access

    /** The user has to choose an account or agree, on this screen. */
    class Needed(val screen: IntentSender) : Access

    /** The account cannot be used, for example because it was removed from the phone. */
    data object Unavailable : Access
}

/** Access to Google Drive on this phone. The methods block and must not be called on the main thread. */
interface GoogleAuthorization {
    /** Asks for access with [account]. Without one, the user is always asked to choose. */
    @Throws(IOException::class)
    fun request(account: String?): Access

    /** The token from the result of the screen, or null if the user did not agree. */
    @Throws(IOException::class)
    fun result(data: Intent): String?

    /** Google keeps tokens on the phone and would return a rejected one again. */
    @Throws(IOException::class)
    fun clearToken(token: String)
}

/** Has only the status code, because Google's own message could name the account. */
class GoogleException(status: Int) : IOException("Google Play services: status $status") {
    /** Trying again later can help. Otherwise the phone has no Play services, or Google does not know this app. */
    val temporary = status in setOf(
        CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT, CommonStatusCodes.INTERRUPTED, CommonStatusCodes.CANCELED,
        CommonStatusCodes.CONNECTION_SUSPENDED_DURING_CALL, CommonStatusCodes.RECONNECTION_TIMED_OUT,
        CommonStatusCodes.RECONNECTION_TIMED_OUT_DURING_UPDATE, CommonStatusCodes.INTERNAL_ERROR, CommonStatusCodes.ERROR,
        CommonStatusCodes.REMOTE_EXCEPTION,
    )
}

/** See https://developer.android.com/identity/authorization */
class PlayServicesAuthorization(private val client: AuthorizationClient) : GoogleAuthorization {
    constructor(context: Context) : this(Identity.getAuthorizationClient(context.applicationContext))

    override fun request(account: String?): Access {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_SCOPE)))
        // Without either, Google would quietly use the account that was chosen last time.
        if (account != null) request.setAccount(Account(account, GOOGLE_ACCOUNT))
        else request.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
        val result = try {
            await(client.authorize(request.build()))
        } catch (e: ApiException) {
            if (e.statusCode in ACCOUNT_PROBLEMS) return Access.Unavailable
            throw GoogleException(e.statusCode)
        }
        result.pendingIntent?.let { return Access.Needed(it.intentSender) }
        return Access.Granted(result.accessToken ?: throw GoogleException(CommonStatusCodes.INTERNAL_ERROR))
    }

    override fun result(data: Intent): String? = try {
        client.getAuthorizationResultFromIntent(data).accessToken
    } catch (e: ApiException) {
        if (e.statusCode == CommonStatusCodes.CANCELED) null else throw GoogleException(e.statusCode)
    }

    override fun clearToken(token: String) {
        try {
            await(client.clearToken(ClearTokenRequest.builder().setToken(token).build()))
        } catch (e: ApiException) {
            throw GoogleException(e.statusCode)
        }
    }

    internal companion object {
        const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive"
        const val GOOGLE_ACCOUNT = "com.google"

        val ACCOUNT_PROBLEMS = setOf(
            CommonStatusCodes.SIGN_IN_REQUIRED,
            CommonStatusCodes.INVALID_ACCOUNT,
            CommonStatusCodes.RESOLUTION_REQUIRED,
        )
    }
}

/** Every failure other than an [ApiException] becomes an [IOException]. */
internal fun <T> await(task: Task<T>, seconds: Long = 30): T = try {
    Tasks.await(task, seconds, TimeUnit.SECONDS)
} catch (e: ExecutionException) {
    throw e.cause as? ApiException ?: IOException("Google Play services: ${e.cause?.javaClass?.simpleName}")
} catch (_: CancellationException) {
    throw IOException("Google Play services cancelled the request")
} catch (_: TimeoutException) {
    throw IOException("Google Play services did not answer")
} catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    throw InterruptedIOException("Interrupted")
}
