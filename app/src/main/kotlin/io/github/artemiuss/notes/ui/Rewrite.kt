package io.github.artemiuss.notes.ui

/**
 * A change of many places that is one [edit], and so one step in the undo history. [count] is the number of places, and
 * [move] tells where a position in the old text is in the new one.
 */
internal class Rewrite(val edit: Edit, val count: Int, val move: (Int) -> Int) {
    companion object {
        /** The edit is only as large as it has to be, because the changed lines are laid out again. */
        fun between(old: String, new: String, count: Int, move: (Int) -> Int): Rewrite {
            val change = TextChange.between(old, new)
            val text = new.substring(change.start, change.start + change.inserted)
            return Rewrite(Edit(change.start, change.end, text), count, move)
        }
    }
}

/**
 * Puts [new] in the place of all [matches], which have the same [length] and do not overlap. What is new in the text is not
 * searched again. Returns null if all of them are the same as [new] already.
 */
internal fun replaceAll(text: String, matches: List<Int>, length: Int, new: String): Rewrite? {
    val places = matches.filterNot { new.length == length && text.startsWith(new, it) }.toIntArray()
    if (places.isEmpty()) return null
    val (from, to) = places.first() to places.last() + length
    val growth = new.length - length
    val result = StringBuilder(to - from + places.size * growth)
    var at = from
    for (place in places) {
        result.append(text, at, place).append(new)
        at = place + length
    }
    return Rewrite(Edit(from, to, result.toString()), places.size) { position ->
        val before = places.binarySearch(position - length).let { if (it >= 0) it + 1 else -it - 1 }
        // A position inside a match goes behind what is there now.
        if (before < places.size && places[before] < position) places[before] + before * growth + new.length
        else position + before * growth
    }
}
