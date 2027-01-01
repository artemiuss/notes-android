package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertNotNull

class RecoveryTest {
    @Test
    fun editingAnUnrelatedNoteDoesNotEraseTheRecoveredVersion() {
        val w = TableWorld()
        val a = w.synced("A.md", "one")
        val b = w.synced("B.md", "copied")
        w.edit(a, "mine")
        // Someone copied B into A just before the upload to A arrived.
        w.drive.before(TableCall.UPDATE, "file-1") { w.drive.edit("file-1", "copied") }
        w.sync()
        w.drive.checkHooks()
        w.edit(b, "another")
        w.sync()
        w.notes.cleanUp()
        assertNotNull(w.texts.stored[tableHash("copied")], w.state())
    }
}
