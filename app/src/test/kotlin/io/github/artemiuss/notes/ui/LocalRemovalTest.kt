package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.SyncEngine
import io.github.artemiuss.notes.ui.Samples.connected
import kotlin.test.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocalRemovalTest : AppTest() {
    @Test
    fun deleteFromPhoneDoesNotTrashAFileWhenAccessReturns() {
        services.connected()
        services.storage.transaction { folderId = InMemoryDrive.FOLDER }
        services.notes.create("A", "text".toByteArray())
        val drive = InMemoryDrive()
        val engine = SyncEngine(services.notes, drive)
        engine.run()
        val original = drive.ids.single()
        // The folder is available, but the listing omits the file and the lookup returns 404.
        SyncEngine(services.notes, InMemoryDrive()).run()
        assertEquals(Mark.NOT_IN_DRIVE, services.notes.list().single().mark)
        start()
        tapIcon(resources.getQuantityString(R.plurals.sync_attention, 1, 1))
        tap(R.string.delete_from_phone)
        waitUntil { services.notes.list().isEmpty() }
        engine.run()
        assertEquals(listOf(original), drive.ids)
    }
}
