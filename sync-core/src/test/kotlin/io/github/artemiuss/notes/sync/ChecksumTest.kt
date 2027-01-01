package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ChecksumTest {
    @Test
    fun damagedDownloadsShouldNotReportSuccess() {
        val w = TableWorld()
        w.synced("A.md", "old")
        w.drive.edit("file-1", "changed")
        w.drive.damageDownloads = true
        val result = w.engine.run()
        assertEquals(3, w.drive.calls.count { it == TableCall.DOWNLOAD })
        assertNotEquals<SyncResult>(SyncResult.Finished(0), result, w.state())
        assertEquals(1, w.events(Event.Kind.FAILED).size)
        w.drive.damageDownloads = false
        assertEquals<SyncResult>(SyncResult.Finished(0), w.engine.run())
        assertEquals("changed", w.notes.open("note-1")!!.bytes.decodeToString())
    }
}
