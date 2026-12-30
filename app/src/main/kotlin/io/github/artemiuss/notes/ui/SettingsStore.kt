package io.github.artemiuss.notes.ui

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class Theme { SYSTEM, LIGHT, DARK }

/** The first ones have letters of the same width. [title] is the name of a font that comes with the app. */
enum class NoteTypeface(val title: String? = null, val monospaced: Boolean = true) {
    MONOSPACE,
    JETBRAINS_MONO("JetBrains Mono"),
    ANONYMOUS_PRO("Anonymous Pro"),
    CASCADIA_MONO("Cascadia Mono"),
    COUSINE("Cousine"),
    FANTASQUE_SANS_MONO("Fantasque Sans Mono"),
    FIRA_CODE("Fira Code"),
    GEIST_MONO("Geist Mono"),
    GO_MONO("Go Mono"),
    HACK("Hack"),
    IBM_PLEX_MONO("IBM Plex Mono"),
    IOSEVKA("Iosevka Fixed"),
    MAPLE_MONO("Maple Mono"),
    MARTIAN_MONO("Martian Mono"),
    PT_MONO("PT Mono"),
    ROBOTO_MONO("Roboto Mono"),
    SOURCE_CODE_PRO("Source Code Pro"),
    UBUNTU_MONO("Ubuntu Mono"),
    VICTOR_MONO("Victor Mono"),
    SANS(monospaced = false),
    SERIF(monospaced = false),
    PT_SANS("PT Sans", monospaced = false),
    PT_SERIF("PT Serif", monospaced = false),
}

/** The height of a line of the note text, as a multiple of the font size. */
enum class LineSpacing(val factor: Float) {
    TIGHT(1.35f),

    /** 23 px for 14 px in the mockup. */
    NORMAL(23f / 14),
    WIDE(2f),
}

/** How much space the entries of a list take. */
enum class ListDensity { COMFORTABLE, COMPACT }

enum class SortBy { DATE, NAME }

data class Settings(
    val theme: Theme = Theme.SYSTEM,
    /** Of the note text, in sp. */
    val fontSize: Int = 14,
    val typeface: NoteTypeface = NoteTypeface.MONOSPACE,
    /** Without it, long lines go beyond the edge of the screen and the text scrolls sideways. */
    val wrapLines: Boolean = true,
    val lineNumbers: Boolean = true,
    val currentLine: Boolean = true,
    /** Whether the editor shows the Markdown of a .md file, such as headings and bold text. */
    val highlight: Boolean = true,
    val lineSpacing: LineSpacing = LineSpacing.NORMAL,
    /** Whether a new line begins like the one before. Lists go on in either case. */
    val autoIndent: Boolean = true,
    val autoCapitals: Boolean = false,
    /** The word suggestions of the keyboard, which also correct words. */
    val suggestions: Boolean = false,
    /** Buttons with Markdown characters above the keyboard. */
    val symbolRow: Boolean = true,
    /** Links are underlined and a tap opens them, unless the user is typing. Without it, they are like other text. */
    val links: Boolean = true,
    val previews: Boolean = true,
    val sizes: Boolean = true,
    /** Lines between the notes in the list. */
    val separators: Boolean = false,
    /** Of the names and texts in the list of notes. */
    val listTypeface: NoteTypeface = NoteTypeface.SANS,
    val density: ListDensity = ListDensity.COMFORTABLE,
    val sortBy: SortBy = SortBy.DATE,
    val ascending: Boolean = false,
    /** IDs of the notes at the top of the list. Only this phone knows them. */
    val pinned: Set<String> = emptySet(),
    val appLock: Boolean = false,
    val openLast: Boolean = false,
    /** Whether the user is asked before the editor with a changed text closes. */
    val confirmChanges: Boolean = true,
    /** The ID of the note that is open. Null while the list is on the screen. Only kept if [openLast] is on. */
    val lastNote: String? = null,
    /** The stored settings were damaged, and the user does not know yet that they are gone. */
    val lost: Boolean = false,
    /** Whether GitHub is asked once a day for a new version. Off, because the app otherwise talks only to Google. */
    val dailyCheck: Boolean = false,
) {
    companion object {
        val FONT_SIZES = 10..28
    }
}

/** What the user has chosen for the screens. There must be only one instance per process. */
class SettingsStore(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(
        PreferenceDataStoreFactory.create(ReplaceFileCorruptionHandler { unreadable }) {
            context.applicationContext.preferencesDataStoreFile("settings")
        },
    )

    val settings: Flow<Settings> = store.data
        .catch { if (it is IOException) emit(unreadable) else throw it }
        .map(::read)
        .distinctUntilChanged()

    /** Returns false if they cannot be stored. Then they stay as they were. */
    suspend fun update(change: (Settings) -> Settings): Boolean {
        return try {
            store.edit { preferences ->
                val new = change(read(preferences))
                preferences[THEME] = new.theme.name
                preferences[FONT_SIZE] = new.fontSize
                preferences[TYPEFACE] = new.typeface.name
                preferences[WRAP_LINES] = new.wrapLines
                preferences[LINE_NUMBERS] = new.lineNumbers
                preferences[CURRENT_LINE] = new.currentLine
                preferences[HIGHLIGHT] = new.highlight
                preferences[LINE_SPACING] = new.lineSpacing.name
                preferences[AUTO_INDENT] = new.autoIndent
                preferences[AUTO_CAPITALS] = new.autoCapitals
                preferences[SUGGESTIONS] = new.suggestions
                preferences[SYMBOL_ROW] = new.symbolRow
                preferences[LINKS] = new.links
                preferences[PREVIEWS] = new.previews
                preferences[SIZES] = new.sizes
                preferences[SEPARATORS] = new.separators
                preferences[LIST_TYPEFACE] = new.listTypeface.name
                preferences[CONFIRM_CHANGES] = new.confirmChanges
                preferences[DENSITY] = new.density.name
                preferences[SORT_BY] = new.sortBy.name
                preferences[ASCENDING] = new.ascending
                preferences[PINNED] = new.pinned
                preferences[APP_LOCK] = new.appLock
                preferences[OPEN_LAST] = new.openLast
                preferences[DAILY_CHECK] = new.dailyCheck
                if (new.lost) preferences[LOST] = true else preferences.remove(LOST)
                if (new.lastNote == null) preferences.remove(LAST_NOTE) else preferences[LAST_NOTE] = new.lastNote
            }
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun read(preferences: Preferences): Settings {
        val default = Settings()
        return Settings(
            theme = Theme.entries.find { it.name == preferences[THEME] } ?: default.theme,
            fontSize = (preferences[FONT_SIZE] ?: default.fontSize).coerceIn(Settings.FONT_SIZES),
            typeface = NoteTypeface.entries.find { it.name == preferences[TYPEFACE] } ?: default.typeface,
            wrapLines = preferences[WRAP_LINES] ?: default.wrapLines,
            lineNumbers = preferences[LINE_NUMBERS] ?: default.lineNumbers,
            currentLine = preferences[CURRENT_LINE] ?: default.currentLine,
            highlight = preferences[HIGHLIGHT] ?: default.highlight,
            lineSpacing = LineSpacing.entries.find { it.name == preferences[LINE_SPACING] } ?: default.lineSpacing,
            autoIndent = preferences[AUTO_INDENT] ?: default.autoIndent,
            autoCapitals = preferences[AUTO_CAPITALS] ?: default.autoCapitals,
            suggestions = preferences[SUGGESTIONS] ?: default.suggestions,
            symbolRow = preferences[SYMBOL_ROW] ?: default.symbolRow,
            links = preferences[LINKS] ?: default.links,
            previews = preferences[PREVIEWS] ?: default.previews,
            sizes = preferences[SIZES] ?: default.sizes,
            separators = preferences[SEPARATORS] ?: default.separators,
            listTypeface = NoteTypeface.entries.find { it.name == preferences[LIST_TYPEFACE] } ?: default.listTypeface,
            confirmChanges = preferences[CONFIRM_CHANGES] ?: default.confirmChanges,
            density = ListDensity.entries.find { it.name == preferences[DENSITY] } ?: default.density,
            sortBy = SortBy.entries.find { it.name == preferences[SORT_BY] } ?: default.sortBy,
            ascending = preferences[ASCENDING] ?: default.ascending,
            pinned = preferences[PINNED] ?: default.pinned,
            appLock = preferences[APP_LOCK] ?: default.appLock,
            openLast = preferences[OPEN_LAST] ?: default.openLast,
            lastNote = preferences[LAST_NOTE],
            lost = preferences[LOST] ?: default.lost,
            dailyCheck = preferences[DAILY_CHECK] ?: default.dailyCheck,
        )
    }

    private companion object {
        val THEME = stringPreferencesKey("theme")
        val FONT_SIZE = intPreferencesKey("font_size")
        val TYPEFACE = stringPreferencesKey("typeface")
        val WRAP_LINES = booleanPreferencesKey("wrap_lines")
        val LINE_NUMBERS = booleanPreferencesKey("line_numbers")
        val CURRENT_LINE = booleanPreferencesKey("current_line")
        val HIGHLIGHT = booleanPreferencesKey("highlight")
        val LINE_SPACING = stringPreferencesKey("line_spacing")
        val AUTO_INDENT = booleanPreferencesKey("auto_indent")
        val AUTO_CAPITALS = booleanPreferencesKey("auto_capitals")
        val SUGGESTIONS = booleanPreferencesKey("suggestions")
        val SYMBOL_ROW = booleanPreferencesKey("symbol_row")
        val LINKS = booleanPreferencesKey("links")
        val PREVIEWS = booleanPreferencesKey("previews")
        val SIZES = booleanPreferencesKey("sizes")
        val SEPARATORS = booleanPreferencesKey("separators")
        val LIST_TYPEFACE = stringPreferencesKey("list_typeface")
        val CONFIRM_CHANGES = booleanPreferencesKey("confirm_changes")
        val DENSITY = stringPreferencesKey("density")
        val SORT_BY = stringPreferencesKey("sort_by")
        val ASCENDING = booleanPreferencesKey("ascending")
        val PINNED = stringSetPreferencesKey("pinned")
        val APP_LOCK = booleanPreferencesKey("app_lock")
        val OPEN_LAST = booleanPreferencesKey("open_last")
        val LAST_NOTE = stringPreferencesKey("last_note")
        val LOST = booleanPreferencesKey("lost")
        val DAILY_CHECK = booleanPreferencesKey("daily_check")

        /**
         * The defaults, but locked: nobody knows any more whether the lock was on. It keeps no owner out, because the
         * phone's own unlock opens it.
         */
        val unreadable = preferencesOf(APP_LOCK to true, LOST to true)
    }
}
