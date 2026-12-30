package io.github.artemiuss.notes.ui

import java.text.Normalizer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class ScriptsTest {
    private fun apart(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)

    private fun find(text: String, query: String): String? {
        val other = otherSpelling(query, text) ?: return null
        return findAll(text, other, letters = true).joinToString { text.substring(it, it + other.length) }
    }

    @Test
    fun `the first letter decides about the direction, but not the x of a box`() {
        assertEquals(true, isRightToLeft("שלום world"))
        assertEquals(true, isRightToLeft("1. (مرحبا)"))
        assertEquals(false, isRightToLeft("Hello עולם"))
        assertEquals(false, isRightToLeft("- [x] milk"))
        assertEquals(true, isRightToLeft("- [x] חלב"))
        assertEquals(true, isRightToLeft("- [X] חלב"))
        assertEquals(false, isRightToLeft("[xx] חלב"))
        assertEquals(false, isRightToLeft("x] חלב"))
        assertNull(isRightToLeft("- [x] 12:30 😀 ---"))
        assertNull(isRightToLeft(""))
        assertEquals(true, isRightToLeft("abc שלום", 4))
        assertEquals(true, isRightToLeft("\uD83A\uDD00"))   // Adlam, which needs two characters for a letter
    }

    @Test
    fun `text from right to left is noticed, and nothing else`() {
        for (text in listOf("a ש", "ﷺ", "ﺍ", "\uD83A\uDD00", "a\u200F")) assertTrue(hasRightToLeft(text), text)
        for (text in listOf("", "Milk їжак", "日本語 한국어 हिन्दी", "😀 – “a” → ½", "\uFEFFa")) assertFalse(hasRightToLeft(text), text)
    }

    @Test
    fun `a cut is never inside a letter`() {
        fun parts(text: String) = text.indices.map { letterStart(text, it) }.distinct()
        assertEquals(listOf(0, 1, 2), parts("abc"))
        assertEquals(listOf(0, 2), parts("कि" + "त"))
        assertEquals(listOf(0, 1), parts("a" + "👨\u200D👩\u200D👧"))
        assertEquals(listOf(0, 4), parts("🇺🇦🇯🇵"))
        assertEquals(listOf(0, 2), parts("𠮷野"))
        assertEquals(listOf(0, 3), parts(apart("ệ") + "n"))
        assertEquals(listOf(0, 3), parts(apart("한") + apart("국")))
        assertEquals(3, letterStart("abc", 9))
        assertEquals(0, letterStart("abc", -1))
        // More accents than any language has.
        val endless = "a" + "\u0301".repeat(500)
        assertEquals(300, letterStart(endless, 300))
    }

    @Test
    fun `long texts are cut between letters, and nothing is lost`() {
        val text = "a" + "क्षि👨\u200D👩\u200D👧𠮷".repeat(1_000)
        val pieces = pieces(text, 100)
        assertEquals(text, pieces.joinToString(""))
        assertTrue(pieces.none { it.first() in "\u093F\u200D" || it.first().isLowSurrogate() })
        assertEquals("a" + "\u0301".repeat(500), pieces("a" + "\u0301".repeat(500), 100).joinToString(""))
        val rows = TextDiff.between("", text).run { rows(emptySet()).map { TextDiff.Row(it) }.filter { it.kind == TextDiff.Kind.ADDED }.map(::text) }
        assertEquals(text, rows.joinToString(""))
        assertTrue(rows.size > 5 && rows.none { it.first() in "\u093F\u200D" || it.first().isLowSurrogate() })
        val parts = RichText(text).pieces().map { it.text }
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.none { it.first() in "\u093F\u200D" || it.first().isLowSurrogate() })
    }

    @Test
    fun `the beginning of a note is cut between letters`() {
        val beginning = TextCache.beginning("a" + "कि".repeat(300))
        assertTrue(beginning.length <= 200 && beginning.endsWith("कि"))
    }

    @Test
    fun `another spelling is found as the text has it`() {
        assertEquals(apart("Tiếng"), find("học " + apart("Tiếng Việt"), "tiếng"))
        assertEquals("tiếng", find("tiếng", apart("tiếng")))
        assertEquals(apart("한국"), find(apart("한국어"), "한국"))
        assertEquals("ＡＢＣ", find("表ＡＢＣ", "abc"))
        assertEquals("abc", find("表abc", "ＡＢＣ"))
        assertEquals("ガス", find("ガス", "ｶﾞｽ"))
        assertNull(find("tea", "coffee"))
        assertNull(find("2", "²"), "not the same letter")
    }

    @Test
    fun `another spelling is not a part of another letter`() {
        assertNull(find(apart("한"), "하"))
        assertNull(find(apart("ấ"), "â"))
        assertEquals(apart("하"), find(apart("한하"), "하"))
    }

    @Test
    fun `the match is visible, also after wide letters`() {
        fun before(text: String, query: String): Int {
            val at = text.indexOf(query)
            return TextCache.excerpt(text, at, at + query.length).start
        }
        val japanese = "今日は天気がとてもよかったので駅前の商店街をゆっくり歩いてから新しくできた喫茶店で珈琲を飲んだ"
        assertEquals(13, before(japanese, "珈琲"), "12 letters and the dots")
        assertEquals(25, before("x".repeat(50) + "tea", "tea"), "as before")
        assertEquals(0, before("珈琲", "珈琲"))
        val hindi = "कि".repeat(40) + "दूध"
        assertTrue(TextCache.excerpt(hindi, 80, 83).text.startsWith("…कि"))
    }
}
