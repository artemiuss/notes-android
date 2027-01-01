package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.sync.Database
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Tx
import io.github.artemiuss.notes.sync.delete
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CompareDeleteTest : AppTest() {
    /**
     * The check and the deletion are one transaction now, so only [moment] 1 is between the tap and the deletion. The later ones
     * are for the day when somebody takes the two apart again.
     *
     * A new text of either note arrives just before the app uses the database for the [moment]th time after the tap.
     */
    private fun changeDuringTheAnswer(moment: Int, changesKept: Boolean) {
        val a = services.notes.create("A$moment", "keep".toByteArray())
        val b = services.notes.create("B$moment", "remove".toByteArray())
        val changed = if (changesKept) a else b
        val calls = AtomicInteger()
        val db = object : Database {
            override fun <T> transaction(block: Tx.() -> T): T {
                if (calls.incrementAndGet() == moment) {
                    services.notes.save(changed.id, changed.text, "new $moment".toByteArray(), changed.name)
                }
                return services.storage.transaction(block)
            }
        }
        val wrapped = object : AppServices by services {
            override val notes = Notes(db, services.storage, services.storage)
        }
        fun version(n: Note) = Version(n, null, "", n.text, notUtf8 = false)
        val done = AtomicBoolean()
        scenario.onActivity {
            val model = AppModel(wrapped, settings)
            services.appScope.launch {
                model.messages.first()
                done.set(true)
            }
            CompareViewModel(model, CompareRoute(a.id, b.id)).keep(version(a), version(b)) {}
        }
        waitUntil { done.get() }
        pause(500)
        val texts = services.notes.list().map { services.notes.bytes(it.text).decodeToString() }
        assertTrue("new $moment" in texts || calls.get() < moment, "only $texts is left")
        if (moment == 1) assertEquals(setOf(a.id, b.id), services.notes.list().map { it.id }.toSet(), "nothing is deleted")
    }

    @Test
    fun compareDoesNotDeleteARevisionThatArrivedDuringTheAnswer() {
        start()
        for (moment in 1..4) changeDuringTheAnswer(moment, changesKept = false).also { clear() }
    }

    /** Otherwise the user would have given up the other text for one that they have not seen. */
    @Test
    fun compareDeletesNothingIfTheKeptNoteHasChanged() {
        start()
        changeDuringTheAnswer(1, changesKept = true)
    }

    private fun clear() = services.notes.list().forEach { services.notes.delete(it.id) }
}
