package io.github.artemiuss.notes.ui

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * How the text of a file is written. The editor works on a text with LF only and without a BOM; [encode] turns it
 * back into what the file had.
 */
data class TextFormat(val crlf: Boolean = false, val bom: Boolean = false) {
    fun encode(text: String): ByteArray {
        val lines = if (crlf) text.replace("\n", "\r\n") else text
        return if (bom) BOM + lines.encodeToByteArray() else lines.encodeToByteArray()
    }

    sealed interface Decoded

    data class Editable(val text: String, val format: TextFormat) : Decoded

    /** [text] is only good for reading: what is not UTF-8 is replaced. */
    data class ReadOnly(val text: String, val reason: Reason) : Decoded

    enum class Reason { NOT_UTF8, TOO_LARGE }

    companion object {
        /** Section 7 of docs/SPEC.md. */
        const val MAX_BYTES = 2 * 1024 * 1024

        private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        fun decode(bytes: ByteArray): Decoded {
            val bom = bytes.size >= BOM.size && BOM.indices.all { bytes[it] == BOM[it] }
            val start = if (bom) BOM.size else 0
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
            } catch (_: CharacterCodingException) {
                return ReadOnly(readable(String(bytes, start, bytes.size - start, Charsets.UTF_8)), Reason.NOT_UTF8)
            }
            if (bytes.size > MAX_BYTES) return ReadOnly(readable(text), Reason.TOO_LARGE)
            val crlf = Regex("\r\n").findAll(text).count()
            val lf = text.count { it == '\n' } - crlf
            return Editable(readable(text), TextFormat(crlf > lf, bom))
        }

        /** For previews, search and read-only views. */
        fun read(bytes: ByteArray): String = when (val decoded = decode(bytes)) {
            is Editable -> decoded.text
            is ReadOnly -> decoded.text
        }

        private fun readable(text: String) = text.replace("\r\n", "\n")
    }
}

/** The smallest part that differs between two texts: [start] until [end] of the old text became [inserted]. */
class TextChange private constructor(val start: Int, val end: Int, val inserted: Int) {
    /** Where a cursor at [position] in the old text belongs in the new one. */
    fun move(position: Int): Int = when {
        position <= start -> position
        position >= end -> position - end + start + inserted
        else -> start + minOf(position - start, inserted)
    }

    companion object {
        fun between(old: String, new: String): TextChange {
            val shorter = minOf(old.length, new.length)
            var start = 0
            while (start < shorter && old[start] == new[start]) start++
            var same = 0
            while (same < shorter - start && old[old.length - 1 - same] == new[new.length - 1 - same]) same++
            return TextChange(start, old.length - same, new.length - same - start)
        }
    }
}
