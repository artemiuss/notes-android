package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.ui.TextFormat.Editable
import io.github.artemiuss.notes.ui.TextFormat.ReadOnly
import io.github.artemiuss.notes.ui.TextFormat.Reason
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.Test

class TextFormatTest {
    private val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    private fun editable(bytes: ByteArray) = assertIs<Editable>(TextFormat.decode(bytes))
    private fun editable(text: String) = editable(text.encodeToByteArray())

    /** What the file becomes when the user appends [typed]. */
    private fun edit(bytes: ByteArray, typed: String) = editable(bytes).let { it.format.encode(it.text + typed) }

    @Test
    fun `LF stays LF`() {
        assertEquals(Editable("a\nb\n", TextFormat()), editable("a\nb\n"))
        assertEquals("a\nb\nc\n", edit("a\nb\n".encodeToByteArray(), "c\n").decodeToString())
    }

    @Test
    fun `CRLF is edited as LF and written back as CRLF`() {
        assertEquals(Editable("a\nb", TextFormat(crlf = true)), editable("a\r\nb"))
        assertEquals("a\r\nb\r\nc", edit("a\r\nb".encodeToByteArray(), "\nc").decodeToString())
    }

    @Test
    fun `a mixed file gets the prevailing line ending on the first edit`() {
        assertEquals("a\r\nb\r\nc\r\nd!", edit("a\r\nb\nc\r\nd".encodeToByteArray(), "!").decodeToString())
        assertEquals("a\nb\nc\nd!", edit("a\nb\r\nc\nd".encodeToByteArray(), "!").decodeToString())
    }

    @Test
    fun `as many of each means LF, like a new note`() {
        assertEquals(TextFormat(), editable("a\r\nb\nc").format)
        assertEquals(TextFormat(), editable("").format)
        assertEquals(TextFormat(), editable("no line ending").format)
    }

    @Test
    fun `a BOM is hidden and kept`() {
        val bytes = bom + "text\r\n".encodeToByteArray()
        assertEquals(Editable("text\n", TextFormat(crlf = true, bom = true)), editable(bytes))
        assertContentEquals(bom + "text\r\n!".encodeToByteArray(), edit(bytes, "!"))
        assertEquals(Editable("", TextFormat(bom = true)), editable(bom))
    }

    @Test
    fun `only the first BOM is one`() {
        val bytes = bom + bom + "text".encodeToByteArray()
        assertEquals("\uFEFFtext", editable(bytes).text)
        assertContentEquals(bytes, edit(bytes, ""))
    }

    @Test
    fun `a missing final newline stays missing`() {
        assertEquals("a\r\nb", edit("a\r\nb".encodeToByteArray(), "").decodeToString())
    }

    @Test
    fun `a CR alone is not a line ending`() {
        assertEquals("a\rb\n", editable("a\rb\n").text)
        assertEquals("a\r\r\nb!", edit("a\r\r\nb".encodeToByteArray(), "!").decodeToString())
    }

    @Test
    fun `anything that is not UTF-8 is read-only`() {
        val invalid = listOf(
            "привет".toByteArray(charset("windows-1251")),
            "text".toByteArray(Charsets.UTF_16),
            byteArrayOf('a'.code.toByte(), 0xC0.toByte(), 0x80.toByte()),                 // overlong
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),                     // a surrogate
            "привет".encodeToByteArray().dropLast(1).toByteArray(),                      // cut in the middle
        )
        for (bytes in invalid) assertEquals(Reason.NOT_UTF8, assertIs<ReadOnly>(TextFormat.decode(bytes)).reason)
    }

    @Test
    fun `old encodings are recognised, and the copy keeps the line breaks`() {
        fun assertRead(text: String, encoding: String, mark: String = "") {
            val bytes = (mark + text).toByteArray(charset(encoding))
            assertEquals(Reason.NOT_UTF8, assertIs<ReadOnly>(TextFormat.decode(bytes)).reason, encoding)
            assertEquals(text.replace("\r\n", "\n"), TextFormat.read(bytes))
            assertEquals(text, TextFormat.toUtf8(bytes).decodeToString())
        }
        assertRead("Список:\r\n- молоко, ёжик № 5\r\n- «хлеб» и I am", "windows-1251")
        assertRead("Я и ты\n", "windows-1251")
        assertRead("Café “Müller”, 5 €\r\nnaïve", "windows-1252")
        assertRead("5 €, £ 7 – “ok”", "windows-1252")
        assertRead("№ 5 – «ok»", "windows-1251")
        assertRead("Привет, 😀\r\n", "UTF-16LE", mark = "\uFEFF")
        assertRead("Привет\n", "UTF-16BE", mark = "\uFEFF")
    }

    @Test
    fun `a damaged UTF-8 file is still read as UTF-8`() {
        val cut = "привет, мир".encodeToByteArray().dropLast(1).toByteArray()
        assertEquals("привет, ми\uFFFD", TextFormat.read(cut))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertEquals("a\uFFFD", TextFormat.read(bom + byteArrayOf('a'.code.toByte(), 0xFF.toByte())))
    }

    @Test
    fun `any bytes can be read`() {
        val random = Random(3)
        repeat(3000) { TextFormat.toUtf8(random.nextBytes(random.nextInt(0, 40))) }
    }

    @Test
    fun `more than 2 MB is read-only`() {
        val largest = ByteArray(2 * 1024 * 1024) { 'a'.code.toByte() }
        assertIs<Editable>(TextFormat.decode(largest))
        val decoded = assertIs<ReadOnly>(TextFormat.decode(largest + largest[0]))
        assertEquals(Reason.TOO_LARGE, decoded.reason)
        assertEquals(largest.size + 1, decoded.text.length)
    }

    @Test
    fun `a file with one kind of line ending always survives a round trip`() {
        val random = Random(20261229)
        repeat(3000) {
            val ending = if (random.nextBoolean()) "\r\n" else "\n"
            val lines = List(random.nextInt(0, 6)) {
                buildString {
                    repeat(random.nextInt(0, 8)) { append(listOf("a", "ы", "€", "😀", "\r", "\t", "\u0000", " ").random(random)) }
                }.trimEnd('\r')
            }
            val bytes = (if (random.nextBoolean()) bom else ByteArray(0)) + lines.joinToString(ending).encodeToByteArray()
            assertContentEquals(bytes, edit(bytes, ""))
        }
    }

    @Test
    fun `a cursor keeps its place when the text around it changes`() {
        fun move(old: String, position: Int, new: String) = TextChange.between(old, new).move(position)
        assertEquals(3, move("one two", 3, "one two three"))
        assertEquals(11, move("one two", 7, "zero, one two").let { it - 2 })
        assertEquals(4, move("one two", 4, "one 2"))
        assertEquals(5, move("one two", 6, "one 2"))
        assertEquals(0, move("one two", 5, ""))
        assertEquals(0, move("", 0, "text"))
        assertEquals(2, move("aaaa", 2, "aaaaa"))
    }

    @Test
    fun `a moved cursor is always inside the new text`() {
        val random = Random(1)
        fun text() = buildString { repeat(random.nextInt(0, 6)) { append("ab".random(random)) } }
        repeat(5000) {
            val (old, new) = text() to text()
            val change = TextChange.between(old, new)
            assertEquals(new, old.replaceRange(change.start, change.end, new.substring(change.start, change.start + change.inserted)))
            for (position in 0..old.length) assert(change.move(position) in 0..new.length)
        }
    }
}
