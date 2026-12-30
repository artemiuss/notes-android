package io.github.artemiuss.notes.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import io.github.artemiuss.notes.App
import io.github.artemiuss.notes.updates.SelfUpdate.Problem
import java.io.File
import java.io.IOException

/** The rules are those of https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams */
class AndroidUpdatePhone(private val context: Context) : UpdatePhone {
    private val packages: PackageManager = context.packageManager
    private val installer: PackageInstaller get() = packages.packageInstaller

    override val mayInstall: Boolean get() = packages.canRequestPackageInstalls()

    override val isMetered: Boolean
        get() = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /**
     * Android checks the ID, the version and the key again. Here, the user gets to know what is wrong, and a wrong file
     * does not even get to the question of Android.
     */
    override fun check(file: File, release: Release): Problem? {
        val new = packages.getPackageArchiveInfo(file.path, SIGNERS) ?: return Problem.WRONG_FILE
        val own = packages.getPackageInfo(context.packageName, SIGNERS)
        val signers = signers(own)
        return when {
            new.packageName != own.packageName || new.versionName != release.version -> Problem.WRONG_FILE
            PackageInfoCompat.getLongVersionCode(new) <= PackageInfoCompat.getLongVersionCode(own) -> Problem.NOTHING_NEW
            signers.isEmpty() || signers(new) != signers -> Problem.WRONG_KEY
            else -> null
        }
    }

    /** Empty if Android does not say. For a file, some versions fill only the old field. */
    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.signingInfo?.apkContentsSigners else null
        return (signers?.takeIf { it.isNotEmpty() } ?: info.signatures).orEmpty().mapTo(HashSet()) { it.toCharsString() }
    }

    internal fun parameters(apk: Apk) = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(context.packageName)
        setSize(apk.size)
        setInstallReason(PackageManager.INSTALL_REASON_USER)
        // Android decides by itself whether it agrees. It needs the permission from the manifest for that.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(SessionParams.USER_ACTION_NOT_REQUIRED)
    }

    override fun stage(file: File, apk: Apk): Int = attempt {
        val id = installer.createSession(parameters(apk))
        try {
            installer.openSession(id).use { session ->
                val sha256 = session.openWrite("update.apk", 0, apk.size).use { out ->
                    file.copyWithSha256(out).also { session.fsync(out) }
                }
                if (sha256 != apk.sha256) throw UpdateException(Problem.WRONG_FILE)
            }
        } catch (e: Exception) {
            abandon(id)
            throw e
        }
        id
    }

    /**
     * Where Android sends its answers. It adds them to the intent, so the intent must be mutable: Android 15 and newer
     * refuse another one. It is explicit, so it can only get to the receiver of this app.
     */
    internal fun answerTo(session: Int): PendingIntent {
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(context, UpdateResultReceiver::class.java)
        return PendingIntent.getBroadcast(context, session, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
    }

    override fun commit(session: Int) = attempt {
        installer.openSession(session).use { it.commit(answerTo(session).intentSender) }
    }

    private fun <T> attempt(block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        throw UpdateException(Problem.NO_SPACE)
    } catch (_: SecurityException) {
        throw UpdateException(Problem.BLOCKED)   // for example, a restricted user
    } catch (_: IllegalStateException) {
        throw UpdateException(Problem.REFUSED)
    } catch (_: IllegalArgumentException) {
        throw UpdateException(Problem.REFUSED)
    }

    override fun abandon(session: Int) {
        try {
            installer.abandonSession(session)
        } catch (_: SecurityException) {
            // It has ended by itself.
        }
    }

    override fun isOpen(session: Int) = installer.getSessionInfo(session) != null

    override fun abandonOld() {
        // Without this field, a session that waits for the user would be hit as well. Android removes old ones after a day.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        installer.mySessions.filterNot { it.isCommitted }.forEach { abandon(it.sessionId) }
    }

    private companion object {
        @Suppress("DEPRECATION")
        val SIGNERS = PackageManager.GET_SIGNATURES or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0
    }
}

/** What Android says about the installation. Only Android can send this, through the intent from [AndroidUpdatePhone]. */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val update = (context.applicationContext as? App)?.installer as? SelfUpdate ?: return
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            ?.takeIf { status == PackageInstaller.STATUS_PENDING_USER_ACTION }
        update.answered(session, if (confirmation == null) problem(status) else null, confirmation)
    }

    internal companion object {
        fun problem(status: Int): Problem? = when (status) {
            PackageInstaller.STATUS_SUCCESS -> null
            PackageInstaller.STATUS_FAILURE_ABORTED -> Problem.DECLINED
            PackageInstaller.STATUS_FAILURE_BLOCKED -> Problem.BLOCKED
            PackageInstaller.STATUS_FAILURE_CONFLICT -> Problem.WRONG_KEY
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> Problem.INCOMPATIBLE
            PackageInstaller.STATUS_FAILURE_INVALID -> Problem.WRONG_FILE
            PackageInstaller.STATUS_FAILURE_STORAGE -> Problem.NO_SPACE
            else -> Problem.REFUSED
        }
    }
}
