package io.github.artemiuss.notes.storage

import android.content.Context
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.sync.TextStore
import io.github.artemiuss.notes.sync.textHash
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Each text is a file named by its hash. There must be only one instance per directory: the first use removes the
 * unfinished files that a stopped process has left.
 */
class FileTextStore internal constructor(private val directory: File, private val disk: Disk) : TextStore {
    constructor(directory: File) : this(directory, Disk())

    constructor(context: Context) : this(File(context.filesDir, "texts"))

    /** Runs once, before anything is written, so it cannot remove a file that is being written now. */
    private val prepared: Unit by lazy {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("The texts have no directory")
        directory.parentFile?.let { disk.syncDirectory(it) }
        names().filter { it.endsWith(UNFINISHED) }.forEach { File(directory, it).delete() }
    }

    override fun put(hash: TextHash, bytes: ByteArray) {
        val file = file(hash)
        require(textHash(bytes) == hash) { "The text does not match its hash" }
        prepared
        val unfinished = File(directory, "${UUID.randomUUID()}$UNFINISHED")
        try {
            disk.write(unfinished, bytes)
            disk.rename(unfinished, file)
        } finally {
            unfinished.delete()
        }
        disk.syncDirectory(directory)
    }

    override fun get(hash: TextHash): ByteArray? {
        val file = file(hash)
        return try {
            file.readBytes()
        } catch (_: FileNotFoundException) {
            // Android reports every failure to open a file this way.
            if (file.exists()) throw IOException("A text could not be opened")
            null
        }
    }

    override fun hashes(): Set<TextHash> {
        prepared
        return names().filterTo(HashSet()) { HASH.matches(it) }
    }

    override fun remove(hash: TextHash) {
        val file = file(hash)
        if (!file.delete() && file.exists()) throw IOException("A text could not be removed")
    }

    private fun names(): Array<String> = directory.list() ?: throw IOException("The texts could not be listed")

    private fun file(hash: TextHash): File {
        require(HASH.matches(hash)) { "Not a text hash" }
        return File(directory, hash)
    }

    private companion object {
        val HASH = Regex("[0-9a-f]{32}")
        const val UNFINISHED = ".tmp"
    }
}

/** The steps of storing a text. Tests let them fail. */
internal open class Disk {
    open fun write(file: File, bytes: ByteArray) {
        FileOutputStream(file).use {
            it.write(bytes)
            it.fd.sync()
        }
    }

    open fun rename(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: FileSystemException) {
            throw IOException("A text could not be renamed: ${e.reason}")   // the original message has the hash
        }
    }

    /** Without this, a power cut could undo a rename. */
    open fun syncDirectory(directory: File) {
        // A channel refuses to work on an interrupted thread, but a text must be saved there as well.
        val interrupted = Thread.interrupted()
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}
