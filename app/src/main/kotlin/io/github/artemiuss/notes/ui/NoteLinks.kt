package io.github.artemiuss.notes.ui

import java.util.EnumSet
import org.nibor.autolink.LinkExtractor
import org.nibor.autolink.LinkType

/** An address in a line of plain text: [start] until [end] are what the user sees of it. */
internal data class NoteLink(val start: Int, val end: Int, val address: String)

private val EXTRACTOR = LinkExtractor.builder().linkTypes(EnumSet.of(LinkType.URL, LinkType.WWW, LinkType.EMAIL)).build()

/** `[label](address)` and `[label](<address> "title")`. */
private val MARKDOWN = Regex("""\[[^\[\]]*]\(<?([^\s()<>]+(?:\([^\s()<>]*\)[^\s()<>]*)*)>?(?:\s+["'][^"']*["'])?\)""")

/** A longer line is hardly written by a person, and looking for links in it for every drawing would take too long. */
internal const val LONGEST_LINE = 5_000

/** The links of one line that may be opened, see [canOpen], from left to right. */
internal fun linksIn(line: String): List<NoteLink> {
    if (line.length > LONGEST_LINE || '.' !in line && ':' !in line) return emptyList()
    val named = MARKDOWN.findAll(line).map { NoteLink(it.range.first, it.range.last + 1, it.groupValues[1]) }.toList()
    val plain = EXTRACTOR.extractLinks(line).mapNotNull { span ->
        // The address in the brackets belongs to the whole link.
        if (named.any { span.beginIndex < it.end && span.endIndex > it.start }) return@mapNotNull null
        val text = line.substring(span.beginIndex, span.endIndex)
        val address = when (span.type) {
            LinkType.WWW -> "https://$text"
            LinkType.EMAIL -> "mailto:$text"
            else -> text
        }
        NoteLink(span.beginIndex, span.endIndex, address)
    }
    return (named + plain).filter { canOpen(it.address) }.sortedBy { it.start }
}
