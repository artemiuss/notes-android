package io.github.artemiuss.notes.ui

import java.text.BreakIterator
import java.text.Normalizer

// What the app has to know about the scripts of the world.

// --- direction -----------------------------------------------------------------------------------------------------------

/**
 * Whether a text is written from right to left, or null if it has no letters. The first letter decides, as everywhere on
 * Android. The x of a ticked box is not a letter: a line must not go to the other side when its box is ticked.
 */
internal fun isRightToLeft(text: CharSequence, start: Int = 0, end: Int = text.length): Boolean? {
    var at = start
    while (at < end) {
        val point = Character.codePointAt(text, at)
        when (Character.getDirectionality(point)) {
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> {
                val ticked = (point == 'x'.code || point == 'X'.code) && at > start && text[at - 1] == '[' && at + 1 < end && text[at + 1] == ']'
                if (!ticked) return false
            }
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
        }
        at += Character.charCount(point)
    }
    return null
}

/** Whether anything in the text can be written from right to left. In most notes nothing is, and then none of this costs anything. */
internal fun hasRightToLeft(text: CharSequence): Boolean = text.any {
    // Hebrew and Arabic, their other forms, invisible marks for the direction, and the halves of rare letters.
    it >= '\u0590' && (it <= '\u08FF' || it == '\u200F' || it == '\u202B' || it == '\u202E' || it == '\u2067' ||
        it in '\uD802'..'\uD803' || it in '\uD83A'..'\uD83B' || it in '\uFB1D'..'\uFDFF' || it in '\uFE70'..'\uFEFE')
}

// --- letters -------------------------------------------------------------------------------------------------------------

/** For cuts: [position], or the beginning of the letter around it. Accents, vowel signs and the parts of an emoji belong to a letter. */
internal fun letterStart(text: String, position: Int): Int {
    if (position <= 0 || position >= text.length) return position.coerceIn(0, text.length)
    if (text[position] < '\u0300' && text[position - 1] < '\u0300') return position
    val from = maxOf(0, position - LONGEST_LETTER)
    val letters = BreakIterator.getCharacterInstance()
    letters.setText(text.substring(from, minOf(position + LONGEST_LETTER, text.length)))
    if (letters.isBoundary(position - from)) return position
    val start = from + letters.preceding(position - from)
    // Without a beginning nearby, at least a character stays whole.
    return if (start > from || from == 0) start else if (text[position].isLowSurrogate()) position - 1 else position
}

private const val LONGEST_LETTER = 64

/** Chinese, Japanese and Korean characters are as wide as two Latin letters. */
internal fun isWide(char: Char): Boolean = char >= '\u1100' &&
    (char <= '\u115F' || char in '\u2E80'..'\uA4CF' || char in '\uAC00'..'\uD7A3' || char in '\uF900'..'\uFAFF' ||
        char in '\uFE30'..'\uFE6F' || char in '\uFF00'..'\uFF60' || char in '\uFFE0'..'\uFFE6')

// --- search --------------------------------------------------------------------------------------------------------------

/**
 * How [text] writes the [query] that was not found in it, or null if it does not have it. The same letters can be written
 * in several ways: as one sign or with their accents behind them, and in East Asia with full width. The text itself is
 * never changed for this, so all places in it stay valid.
 */
internal fun otherSpelling(query: String, text: String): String? =
    otherSpellings(query).firstOrNull { findAll(text, it, letters = true).isNotEmpty() }

private fun otherSpellings(query: String): List<String> {
    val narrow = FULL_WIDTH.replace(query) { Normalizer.normalize(it.value, Normalizer.Form.NFKC) }
    val wide = String(CharArray(query.length) { query[it].let { char -> if (char in '!'..'~') char + 0xFEE0 else char } })
    return listOf(query, narrow, wide).flatMap {
        listOf(it, Normalizer.normalize(it, Normalizer.Form.NFC), Normalizer.normalize(it, Normalizer.Form.NFD))
    }.distinct() - query
}

private val FULL_WIDTH = Regex("[\uFF01-\uFFEE]+")
