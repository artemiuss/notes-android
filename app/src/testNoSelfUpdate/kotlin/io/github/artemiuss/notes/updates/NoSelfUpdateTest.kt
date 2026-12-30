package io.github.artemiuss.notes.updates

import android.content.pm.PackageManager
import io.github.artemiuss.notes.RealAppTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A build with `-Pnotes.noSelfUpdate` or `-Pnotes.personal`. */
@RunWith(RobolectricTestRunner::class)
class NoSelfUpdateTest : RealAppTest() {
    @Test
    fun `there is nothing to install apps with`() {
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS
        val info = app.packageManager.getPackageInfo(app.packageName, flags)
        val permissions = info.requestedPermissions.orEmpty()
        assertFalse(permissions.any { "INSTALL" in it || "UPDATE_PACKAGES" in it }, "${permissions.toList()}")
        assertFalse(info.receivers.orEmpty().any { "Update" in it.name })
        assertFailsWith<ClassNotFoundException> { Class.forName("io.github.artemiuss.notes.updates.SelfUpdate") }
        assertEquals(0, app.resources.getIdentifier("update", "string", "io.github.artemiuss.notes"))
        assertNull(app.installer)
        assertFalse(app.updates.source == UpdateSource.GITHUB)
    }
}
