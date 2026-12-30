package io.github.artemiuss.notes.sync

private val EXTENSIONS = listOf(".md", ".txt")
private val FORBIDDEN = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

/** Windows keeps these names for devices, also with an extension: `con`, `Aux.md`. */
private val DEVICE = Regex("""^(CON|PRN|AUX|NUL|(?:COM|LPT)[0-9¹²³])(?=\s*(?:\.|$))""", RegexOption.IGNORE_CASE)

/** Only these files are notes. The MIME type is not used: it depends on what uploaded the file. */
internal fun isNoteName(name: String): Boolean = EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }

/** Splits `Name.md` into `Name` and `.md`. The extension is empty if it is not one of ours. */
internal fun splitName(name: String): Pair<String, String> {
    val extension = EXTENSIONS.firstOrNull { name.endsWith(it, ignoreCase = true) } ?: return name to ""
    return name.dropLast(extension.length) to name.takeLast(extension.length)
}

/** A name entered by the user, made valid on Windows as well, always with a note extension. */
internal fun cleanName(entered: String, extension: String = ".md"): String {
    val name = entered.replace(FORBIDDEN, "-").trim()
    val (stem, own) = splitName(name)
    return stem.trim().trimEnd('.').ifEmpty { "Untitled" }.replace(DEVICE, "$1-") + own.ifEmpty { extension.ifEmpty { ".md" } }
}

/**
 * A name entered for a folder, made valid on Windows as well, because Google Drive puts the folder there too. Empty if
 * nothing is left of it.
 */
public fun cleanFolderName(entered: String): String {
    val name = entered.replace(FORBIDDEN, "-").trim()
    val end = if (name.length > MAX_FOLDER_NAME && name[MAX_FOLDER_NAME - 1].isHighSurrogate()) MAX_FOLDER_NAME - 1 else MAX_FOLDER_NAME
    return name.take(end).trimEnd { it == '.' || it.isWhitespace() }.replace(DEVICE, "$1-")
}

private const val MAX_FOLDER_NAME = 100

/** `Name (conflict, Pixel 8, 2026-12-29 14-03).md` */
internal fun nameWith(name: String, vararg details: String): String {
    val (stem, extension) = splitName(name).let { it.first to it.second.ifEmpty { ".md" } }
    return "$stem (${details.joinToString(", ") { it.replace(FORBIDDEN, "-") }})$extension"
}

/** Adds a number if the name is taken. Upper and lower case are the same name, as on Windows. */
internal fun uniqueName(wanted: String, taken: Collection<String>): String {
    val used = taken.mapTo(HashSet()) { it.lowercase() }
    if (wanted.lowercase() !in used) return wanted
    val (stem, extension) = splitName(wanted)
    return generateSequence(2) { it + 1 }.map { "$stem ($it)$extension" }.first { it.lowercase() !in used }
}
