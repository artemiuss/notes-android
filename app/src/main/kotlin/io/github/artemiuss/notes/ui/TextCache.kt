package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.DamagedTextException
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.TextHash
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Texts for the list and the search. A text never changes under its hash, so nothing here can become outdated. */
class TextCache(private val notes: Notes, private val io: CoroutineDispatcher = Dispatchers.IO) {
    sealed interface Preview {
        /** [bytes] is the size of the file. */
        data class Text(val text: String, val bytes: Int) : Preview
        data object Damaged : Preview
    }

    /** [name] is where the match is in the name. */
    data class Found(val note: Note, val excerpt: Excerpt?, val name: IntRange? = null)

    /** The part of a text around a match, and where the match is in it. */
    data class Excerpt(val text: String, val start: Int, val end: Int)

    private val previews = Recent<TextHash, Preview>(limit = 1_000) { 1 }
    private val texts = Recent<TextHash, String>(limit = 4_000_000) { it.length }

    /** What is known without reading. */
    fun known(hash: TextHash): Preview? = previews[hash]

    /** Damage is not remembered, because sync can repair a text. */
    suspend fun preview(hash: TextHash): Preview = previews[hash] ?: withContext(io) {
        val bytes = try {
            notes.bytes(hash)
        } catch (_: DamagedTextException) {
            return@withContext Preview.Damaged
        }
        Preview.Text(beginning(TextFormat.read(bytes)), bytes.size).also { previews[hash] = it }
    }

    /**
     * Notes with [query] in the name, then those with it only in the text, both in the given order. Upper and lower
     * case are the same.
     */
    suspend fun search(notes: List<Note>, query: String): List<Found> = withContext(io) {
        notes.mapNotNull { note ->
            ensureActive()
            val text = texts[note.text] ?: read(note.text)?.also { texts[note.text] = it }
            val at = text?.indexOf(query, ignoreCase = true) ?: -1
            val excerpt = if (at >= 0) excerpt(text!!, at, at + query.length) else null
            val inName = note.name.indexOf(query, ignoreCase = true)
            when {
                inName >= 0 -> Found(note, excerpt, inName..<inName + query.length)
                excerpt != null -> Found(note, excerpt)
                else -> null
            }
        }.sortedBy { it.name == null }
    }

    private fun read(hash: TextHash): String? = try {
        TextFormat.read(notes.bytes(hash))
    } catch (_: DamagedTextException) {
        null
    }

    companion object {
        private const val PREVIEW = 200
        private const val BEFORE_MATCH = 24
        private val SPACE = Regex("\\s+")

        fun beginning(text: String): String {
            val start = text.indexOfFirst { !it.isWhitespace() }
            if (start < 0) return ""
            return text.substring(start, minOf(start + 2 * PREVIEW, text.length)).replace(SPACE, " ").take(PREVIEW).trimEnd()
        }

        fun excerpt(text: String, start: Int, end: Int): Excerpt {
            var from = maxOf(0, start - BEFORE_MATCH)
            // Begin with a whole word if there is one.
            if (from > 0) from = text.indexOfAny(charArrayOf(' ', '\n'), from).takeIf { it in from..<start }?.plus(1) ?: from
            val before = (if (from > 0) "…" else "") + text.substring(from, start).replace(SPACE, " ").trimStart()
            val match = text.substring(start, end).replace(SPACE, " ")
            val after = text.substring(end, minOf(end + PREVIEW, text.length)).replace(SPACE, " ").trimEnd()
            return Excerpt(before + match + after, before.length, before.length + match.length)
        }
    }

    /** Keeps what was used last. */
    private class Recent<K, V>(private val limit: Int, private val size: (V) -> Int) {
        private val map = LinkedHashMap<K, V>(16, 0.75f, true)
        private var total = 0

        @Synchronized
        operator fun get(key: K): V? = map[key]

        @Synchronized
        operator fun set(key: K, value: V) {
            map.put(key, value)?.let { total -= size(it) }
            total += size(value)
            val oldest = map.entries.iterator()
            while (total > limit && map.size > 1 && oldest.hasNext()) {
                total -= size(oldest.next().value)
                oldest.remove()
            }
        }
    }
}
