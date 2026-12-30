package io.github.artemiuss.notes.updates

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import io.github.artemiuss.notes.App
import io.github.artemiuss.notes.updates.SelfUpdate.Problem
import io.github.artemiuss.notes.updates.SelfUpdate.State
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowPackageInstaller
import org.robolectric.shadows.ShadowSigningInfo
import org.robolectric.util.ReflectionHelpers

/** The part that talks to Android. The real installation has to be tried on a phone, see docs/releases/README.md. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 36])
class AndroidUpdatePhoneTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val phone = AndroidUpdatePhone(context)
    private val file by lazy { folder.newFile("update.apk").apply { writeText(APK_BYTES) } }
    private val ownKey = Signature("aa")
    private val release = release(APK_BYTES)

    private fun release(text: String): Release {
        val sha256 = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        return assertNotNull(Release.of("v0.4.0", APK_BYTES.length.toLong(), sha256))
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.sign(vararg keys: Signature, onlyOldField: Boolean = false) {
        signatures = arrayOf(*keys)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || onlyOldField) return
        signingInfo = Shadow.newInstanceOf(SigningInfo::class.java)
            .also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(*keys)) }
    }

    @Suppress("DEPRECATION")
    private fun install() {
        val own = context.packageManager.getPackageInfo(context.packageName, 0)
        own.versionCode = 7
        own.sign(ownKey)
        shadowOf(context.packageManager).installPackage(own)
    }

    @Suppress("DEPRECATION")
    private fun archive(id: String = context.packageName, code: Int = 8, name: String = "0.4.0", sign: PackageInfo.() -> Unit = { sign(ownKey) }): Problem? {
        val info = PackageInfo().apply {
            packageName = id
            versionCode = code
            versionName = name
            sign()
        }
        shadowOf(context.packageManager).setPackageArchiveInfo(file.path, info)
        return phone.check(file, release)
    }

    @Test
    fun `only a newer version of this app with the same key is accepted`() {
        install()
        assertNull(archive())
        assertEquals(Problem.WRONG_FILE, archive(id = "io.github.artemiuss.notes"))
        assertEquals(Problem.WRONG_FILE, archive(name = "0.5.0"))
        assertEquals(Problem.NOTHING_NEW, archive(code = 7))
        assertEquals(Problem.NOTHING_NEW, archive(code = 6))
        assertEquals(Problem.WRONG_KEY, archive { sign(Signature("bb")) })
        assertEquals(Problem.WRONG_KEY, archive { sign(ownKey, Signature("bb")) })
        assertEquals(Problem.WRONG_KEY, archive { sign() })
        assertNull(archive { sign(ownKey, onlyOldField = true) }, "some versions fill only this for a file")
        assertEquals(Problem.WRONG_KEY, archive { sign(Signature("bb"), onlyOldField = true) })
    }

    @Test
    fun `something that is no APK is a wrong file`() {
        install()
        assertEquals(Problem.WRONG_FILE, phone.check(file, release))
    }

    @Test
    fun `the session is about this app and asks for no confirmation where Android allows that`() {
        val id = phone.stage(file, release.apk!!)
        val info = assertNotNull(context.packageManager.packageInstaller.getSessionInfo(id))
        assertEquals(context.packageName, info.appPackageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val parameters = phone.parameters(release.apk!!)
            assertEquals(SessionParams.USER_ACTION_NOT_REQUIRED, ReflectionHelpers.getField<Int>(parameters, "requireUserAction"))
        }
        // Android refuses an immutable one for apps with targetSdk 35 or higher.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) assertFalse(phone.answerTo(id).isImmutable)
        val component = shadowOf(phone.answerTo(id)).savedIntent.component
        assertEquals(UpdateResultReceiver::class.java.name, component?.className)
    }

    @Test
    fun `a file that has changed since the download is not handed over`() {
        val e = assertFailsWith<UpdateException> { phone.stage(file, release("something else!").apk!!) }
        assertEquals(Problem.WRONG_FILE, e.problem)
        assertEquals(emptyList(), context.packageManager.packageInstaller.mySessions)
    }

    @Test
    fun `an unknown session is no crash`() {
        phone.abandon(12345)
        assertIs<Problem>(assertFailsWith<UpdateException> { phone.commit(12345) }.problem)
    }

    @Test
    fun `every status has a message, and only success has no problem`() {
        val statuses = 1..8
        assertNull(UpdateResultReceiver.problem(PackageInstaller.STATUS_SUCCESS))
        for (status in statuses) assertNotNull(UpdateResultReceiver.problem(status))
        assertEquals(Problem.REFUSED, UpdateResultReceiver.problem(99))
    }
}

/** With the real App and the receiver from the manifest. */
@RunWith(RobolectricTestRunner::class)
@Config(application = App::class, sdk = [26, 36])
class UpdateAnswerTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val update get() = app.installer as SelfUpdate

    private fun commit(): Pair<Int, ShadowPackageInstaller> {
        val file = app.cacheDir.resolve("test.apk").apply { writeText(APK_BYTES) }
        val sha256 = MessageDigest.getInstance("SHA-256").digest(APK_BYTES.toByteArray()).joinToString("") { "%02x".format(it) }
        runBlocking { update.cleaning?.join() }   // it would end the session, and only the app itself waits for it
        val phone = AndroidUpdatePhone(app)
        val id = phone.stage(file, Release.of("v0.4.0", APK_BYTES.length.toLong(), sha256)!!.apk!!)
        phone.commit(id)
        return id to Shadow.extract(app.packageManager.packageInstaller)
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test
    fun `the answer of Android gets to the app`() {
        val (id, installer) = commit()
        installer.setSessionFails(id)
        idle()
        assertIs<State.Failed>(update.state.value)
    }

    @Test
    fun `a question of Android is kept until the dialog shows it`() {
        val question = Intent("android.content.pm.action.CONFIRM_INSTALL")
        val answer = Intent(app, UpdateResultReceiver::class.java)
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, 5)
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, question)
        app.sendBroadcast(answer)
        idle()
        assertEquals(question.action, assertIs<State.Confirming>(update.state.value).screen.action)
        assertNull(shadowOf(app).nextStartedActivity, "only the dialog starts it, over the app")
    }

    @Test
    fun `the build may ask for installations, and only Android can send an answer`() {
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS)
        val permissions = info.requestedPermissions!!.toSet()
        assertTrue("android.permission.REQUEST_INSTALL_PACKAGES" in permissions)
        assertTrue("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION" in permissions)
        assertEquals(false, info.receivers!!.single { it.name == UpdateResultReceiver::class.java.name }.exported)
    }
}
