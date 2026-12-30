package io.github.artemiuss.notes.ui

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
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

    /** [text] is only good for reading: if the file is not UTF-8, how it has to be read is a guess. */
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
                return ReadOnly(readable(OldEncoding.read(bytes)), Reason.NOT_UTF8)
            }
            if (bytes.size > MAX_BYTES) return ReadOnly(readable(text), Reason.TOO_LARGE)
            val crlf = Regex("\r\n").findAll(text).count()
            val lf = text.count { it == '\n' } - crlf
            return Editable(readable(text), TextFormat(crlf > lf, bom))
        }

        /** The same text in UTF-8, with the line breaks of the file. */
        fun toUtf8(bytes: ByteArray): ByteArray = OldEncoding.read(bytes).encodeToByteArray()

        /** For previews, search and read-only views. */
        fun read(bytes: ByteArray): String = when (val decoded = decode(bytes)) {
            is Editable -> decoded.text
            is ReadOnly -> decoded.text
        }

        private fun readable(text: String) = text.replace("\r\n", "\n")
    }
}

/**
 * Files that are not UTF-8, for example from old versions of Notepad. The bytes do not say which encoding it is, so the
 * app never writes such a file. It only makes a copy in UTF-8 if the user wants one.
 */
private object OldEncoding {
    fun read(bytes: ByteArray): String {
        fun startsWith(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
        val (start, charset) = when {
            startsWith(0xFF, 0xFE) -> 2 to Charsets.UTF_16LE
            startsWith(0xFE, 0xFF) -> 2 to Charsets.UTF_16BE
            startsWith(0xEF, 0xBB, 0xBF) -> 3 to Charsets.UTF_8
            mostlyUtf8(bytes) -> 0 to Charsets.UTF_8
            else -> 0 to Charset.forName(if (isCyrillic(bytes)) "windows-1251" else "windows-1252")
        }
        return String(bytes, start, bytes.size - start, charset)
    }

    /** A file in UTF-8 with a few damaged characters. In another encoding, valid sequences are a rare accident. */
    private fun mostlyUtf8(bytes: ByteArray): Boolean {
        val text = String(bytes, Charsets.UTF_8)
        return text.count { it > '\u007F' && it != '\uFFFD' } > text.count { it == '\uFFFD' }
    }

    /**
     * In Russian, the letters above 127 stand side by side. In Western languages, most stand alone. Without such
     * letters, `€` and `£` decide, which would be letters of Serbian, and otherwise it may be a `№`.
     */
    private fun isCyrillic(bytes: ByteArray): Boolean {
        fun isLetter(index: Int) = index in bytes.indices && bytes[index].toInt().and(0xFF).let { it >= 0xC0 || it == 0xA8 || it == 0xB8 }
        var letters = 0
        var together = 0
        for (index in bytes.indices) if (isLetter(index)) {
            letters++
            if (isLetter(index - 1) || isLetter(index + 1)) together++
        }
        if (letters == 0) return bytes.none { it == 0x80.toByte() || it == 0xA3.toByte() }
        return together * 2 >= letters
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
