package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.sync.textHash
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Random taps in a widget, while an editor is open or not, with slow or full storage, typing, "Save" and "Don't save". */
@OptIn(ExperimentalCoroutinesApi::class)
class TickFuzzTest {
    private class Field(val session: EditorSession) : EditorSession.Screen {
        var text = ""
        init { session.attach(this) }
        override fun show(text: String, selectionStart: Int, selectionEnd: Int) { this.text = text }
        fun type(new: String) { text = new; session.typed(new, this) }
    }

    @Test
    fun `a tap says what really happened`() {
        val answers = HashMap<Ticked, Int>()
        var discards = 0
        for (seed in 1..3000) runTest {
            val random = Random(seed)
            val main = StandardTestDispatcher(testScheduler)
            val io = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    backgroundScope.launch(main) { delay(random.nextLong(0, 300)); block.run() }
                }
            }
            val s = FakeServices(backgroundScope)
            val editors = Editors(s, main, io)
            val note = s.notes.create("N.md", (0 until 5).joinToString("\n") { "- [ ] e$it" }.encodeToByteArray())
            val seen = mutableListOf<TextHash>(note.text)
            fun text() = s.notes.list().single { it.id == note.id }.let { s.notes.bytes(it.text).decodeToString() }
            fun state(text: String, entry: Int) = text.split('\n').find { it.endsWith("] e$entry") }?.get(3)
            val wanted = HashMap<Int, Char>()
            (0 until 5).forEach { wanted[it] = ' ' }
            var field: Field? = null
            var words = 0
            val log = StringBuilder()
            suspend fun settle() { s.storage.diskFull = false; advanceTimeBy(120_000) }
            fun check(where: String) {
                val now = text()
                for ((entry, state) in wanted) assertEquals(state, state(now, entry), "seed $seed, e$entry after $where\n$log\n$now")
                field?.let { assertEquals(it.session.text, it.text, "seed $seed screen\n$log") }
            }
            repeat(25) {
                when (random.nextInt(9)) {
                    0 -> if (field == null) {
                        val session = editors.open(note.id)
                        session.asks = random.nextBoolean()
                        advanceTimeBy(2_000)
                        field = Field(session)
                        log.appendLine("open asks=${session.asks}")
                    } else {
                        editors.close(field.session)
                        field.session.detach(field)
                        field = null
                        log.appendLine("close")
                        settle()
                    }
                    1, 2 -> field?.let { f ->
                        val lines = f.text.split('\n').toMutableList()
                        lines.add(random.nextInt(lines.size + 1), "w${words++}")
                        f.type(lines.joinToString("\n"))
                        log.appendLine("type")
                        advanceTimeBy(random.nextLong(0, 3_000))
                    }
                    3 -> field?.let { f ->
                        s.storage.diskFull = false
                        if (f.session.accept()) log.appendLine("accept")
                    }
                    4 -> field?.let { f ->
                        s.storage.diskFull = false
                        val was = f.session.discard()
                        log.appendLine("discard ${was != null}")
                        if (was != null) discards++
                        settle()
                        check("discard")
                    }
                    else -> {
                        val entry = random.nextInt(5)
                        val hash = if (random.nextInt(3) > 0) s.notes.list().single { it.id == note.id }.text else seen.random(random)
                        val shown = s.notes.bytes(hash).decodeToString()
                        val at = shown.indexOf("] e$entry") - 1
                        val want = if (shown[at] == ' ') 'x' else ' '
                        s.storage.diskFull = random.nextInt(4) == 0
                        log.append("tick e$entry '${shown[at]}'->'$want' full=${s.storage.diskFull}")
                        val tap = async(main) { editors.tick(note.id, hash, at) }
                        val typing = field != null && random.nextInt(3) == 0
                        if (typing) {
                            advanceTimeBy(random.nextLong(0, 900))
                            field.type(field.text + "\nw${words++}")
                            log.append(" typed")
                        }
                        val answer = tap.await()
                        answers.merge(answer, 1, Int::plus)
                        log.appendLine(" = $answer")
                        if (answer == Ticked.DONE) wanted[entry] = want
                        // Not checked here: a key during a failed tick. See the last test of WidgetTickHuntProbeTest.
                        if (answer == Ticked.FAILED && typing) wanted.remove(entry)
                        settle()
                        check("tick")
                    }
                }
                seen += s.notes.list().single { it.id == note.id }.text
            }
            settle()
            assertEquals(1, s.notes.list().size, "seed $seed\n$log")
            check("the end")
            assertTrue(s.notes.saved().all { it.kind == Saved.Kind.DISCARDED })
            assertEquals(textHash(text().encodeToByteArray()), s.notes.list().single().text)
        }
        println("PROBE $answers discards=$discards")
    }
}
