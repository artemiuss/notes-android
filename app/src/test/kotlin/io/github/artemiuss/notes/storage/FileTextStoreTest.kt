package io.github.artemiuss.notes.storage

import io.github.artemiuss.notes.sync.textHash
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileTextStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val directory by lazy { File(temporary.root, "files/texts") }
    private val store by lazy { FileTextStore(directory) }
    private val text = "Привет\r\n".encodeToByteArray()
    private val hash = textHash(text)

    private fun files() = directory.list()!!.toSet()

    @Test
    fun `texts come back exactly, also in a new store`() {
        val texts = listOf(ByteArray(0), text, Random(1).nextBytes(5_000_000), ByteArray(256) { it.toByte() })
        texts.forEach { store.put(textHash(it), it) }
        for (current in listOf(store, FileTextStore(directory))) {
            texts.forEach { assertContentEquals(it, current.get(textHash(it))) }
            assertEquals(texts.map { textHash(it) }.toSet(), current.hashes())
        }
        assertEquals(store.hashes(), files())
    }

    @Test
    fun `a missing text is null`() {
        assertNull(store.get(hash))
        assertEquals(emptySet(), store.hashes())
        store.remove(hash)
        store.put(hash, text)
        store.remove(hash)
        assertNull(store.get(hash))
        assertEquals(emptySet(), files())
    }

    @Test
    fun `a damaged text is replaced`() {
        store.put(hash, text)
        for (damaged in listOf(ByteArray(0), "Прив".encodeToByteArray(), ByteArray(9000))) {
            File(directory, hash).writeBytes(damaged)
            assertContentEquals(damaged, store.get(hash))
            store.put(hash, text)
            assertContentEquals(text, store.get(hash))
        }
        assertEquals(setOf(hash), files())
    }

    @Test
    fun `only a hash becomes a file name`() {
        val outside = File(temporary.root, "files/secret").apply { parentFile!!.mkdirs(); writeText("x") }
        for (wrong in listOf("", "../secret", hash.uppercase(), hash.dropLast(1), hash + "0", "$hash\n", "/$hash", "g" + hash.drop(1))) {
            assertFailsWith<IllegalArgumentException> { store.put(wrong, text) }
            assertFailsWith<IllegalArgumentException> { store.get(wrong) }
            assertFailsWith<IllegalArgumentException> { store.remove(wrong) }
        }
        assertFailsWith<IllegalArgumentException> { store.put(textHash(ByteArray(0)), text) }
        assertTrue(outside.exists())
        assertEquals(emptySet(), store.hashes())
    }

    // --- a stopped process leaves the files as they are at that moment -------------------------------------------

    @Test
    fun `unfinished files are ignored and removed at the next start`() {
        store.put(hash, text)
        val other = "other".encodeToByteArray()
        val partial = File(directory, "1.tmp").apply { writeBytes(other.copyOf(2)) }
        val complete = File(directory, "2.tmp").apply { writeBytes(other) }
        assertEquals(setOf(hash), store.hashes())
        assertTrue(partial.exists() && complete.exists())

        val restarted = FileTextStore(directory)
        assertNull(restarted.get(textHash(other)))
        restarted.put(textHash(other), other)
        assertEquals(setOf(hash, textHash(other)), files())
        assertContentEquals(text, restarted.get(hash))
    }

    @Test
    fun `a text renamed just before the process stopped is complete`() {
        store.hashes()
        File(directory, "1.tmp").writeBytes(text)
        assertTrue(File(directory, "1.tmp").renameTo(File(directory, hash)))
        val restarted = FileTextStore(directory)
        assertEquals(setOf(hash), restarted.hashes())
        assertContentEquals(text, restarted.get(hash))
        restarted.put(hash, text)
        assertContentEquals(text, restarted.get(hash))
    }

    // --- failures ------------------------------------------------------------------------------------------------

    private class FailingDisk(val step: String) : Disk() {
        var failing = false
        val steps = mutableListOf<String>()

        private fun step(name: String) {
            steps += name
            if (failing && name == step) throw IOException("No space left on device")
        }

        override fun write(file: File, bytes: ByteArray) {
            if (failing && step == "write") file.writeBytes(bytes.copyOf(bytes.size / 2))
            step("write")
            super.write(file, bytes)
        }

        override fun rename(from: File, to: File) {
            step("rename")
            super.rename(from, to)
        }

        override fun syncDirectory(directory: File) {
            step("sync ${directory.name}")
            super.syncDirectory(directory)
        }
    }

    @Test
    fun `a failure is reported, leaves no unfinished file and keeps what was there`() {
        for (step in listOf("write", "rename", "sync texts")) {
            val disk = FailingDisk(step)
            val failing = FileTextStore(directory, disk)
            failing.put(hash, text)
            disk.failing = true
            val other = "other $step".encodeToByteArray()
            assertFailsWith<IOException> { failing.put(textHash(other), other) }
            assertFailsWith<IOException> { failing.put(hash, text) }
            assertContentEquals(text, failing.get(hash))
            assertFalse(files().any { it.endsWith(".tmp") })
            disk.failing = false
            failing.put(textHash(other), other)
            assertContentEquals(other, failing.get(textHash(other)))
        }
    }

    @Test
    fun `the steps are in the right order`() {
        val disk = FailingDisk("")
        FileTextStore(directory, disk).put(hash, text)
        assertEquals(listOf("sync files", "write", "rename", "sync texts"), disk.steps)
    }

    @Test
    fun `a directory that cannot be used is an error`() {
        directory.parentFile!!.mkdirs()
        directory.writeText("a file")
        assertFailsWith<IOException> { store.put(hash, text) }
        assertFailsWith<IOException> { store.hashes() }
        directory.delete()
        store.put(hash, text)
        assertContentEquals(text, store.get(hash))
        directory.deleteRecursively()
        assertFailsWith<IOException> { store.hashes() }
    }

    @Test
    fun `an unreadable text is an error and not a missing text`() {
        store.hashes()
        File(directory, hash).mkdir()
        val thrown = assertFailsWith<IOException> { store.get(hash) }
        assertFalse(hash in thrown.stackTraceToString())
    }

    @Test
    fun `a rename that fails does not reveal the hash`() {
        store.hashes()
        File(directory, "$hash/x").mkdirs()
        val thrown = assertFailsWith<IOException> { store.put(hash, text) }
        assertFalse(hash in thrown.stackTraceToString())
        assertEquals(setOf(hash), files())
    }

    @Test
    fun `an interrupted thread can store a text`() {
        var kept = false
        val worker = thread {
            Thread.currentThread().interrupt()
            store.put(hash, text)
            kept = Thread.currentThread().isInterrupted
        }
        worker.join()
        assertTrue(kept)
        assertContentEquals(text, store.get(hash))
    }

    @Test
    fun `several threads can store and read at once`() {
        val problems = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val shared = Random(2).nextBytes(100_000)
        store.put(textHash(shared), shared)
        val threads = (1..8).map { number ->
            thread {
                try {
                    repeat(20) {
                        store.put(textHash(shared), shared)
                        assertContentEquals(shared, store.get(textHash(shared)))
                        val own = "$number $it".encodeToByteArray()
                        store.put(textHash(own), own)
                        assertTrue(textHash(own) in store.hashes())
                    }
                } catch (e: Throwable) {
                    problems += e
                }
            }
        }
        threads.forEach { it.join() }
        assertEquals(emptyList(), problems.toList())
        assertEquals(161, files().size)
    }
}
