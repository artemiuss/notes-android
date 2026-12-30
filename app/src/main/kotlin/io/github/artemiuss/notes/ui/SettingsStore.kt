package io.github.artemiuss.notes.ui

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class Theme { SYSTEM, LIGHT, DARK }

enum class NoteTypeface { MONOSPACE, JETBRAINS_MONO, SANS }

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
    val previews: Boolean = true,
    val density: ListDensity = ListDensity.COMFORTABLE,
    val sortBy: SortBy = SortBy.DATE,
    val ascending: Boolean = false,
) {
    companion object {
        val FONT_SIZES = 10..28
    }
}

/** What the user has chosen for the screens. There must be only one instance per process. */
class SettingsStore(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(
        PreferenceDataStoreFactory.create(ReplaceFileCorruptionHandler { emptyPreferences() }) {
            context.applicationContext.preferencesDataStoreFile("settings")
        },
    )

    val settings: Flow<Settings> = store.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map(::read)
        .distinctUntilChanged()

    /** Settings are not worth an error message: if they cannot be stored, they stay as they were. */
    suspend fun update(change: (Settings) -> Settings) {
        try {
            store.edit { preferences ->
                val new = change(read(preferences))
                preferences[THEME] = new.theme.name
                preferences[FONT_SIZE] = new.fontSize
                preferences[TYPEFACE] = new.typeface.name
                preferences[WRAP_LINES] = new.wrapLines
                preferences[PREVIEWS] = new.previews
                preferences[DENSITY] = new.density.name
                preferences[SORT_BY] = new.sortBy.name
                preferences[ASCENDING] = new.ascending
            }
        } catch (_: IOException) {
        }
    }

    private fun read(preferences: Preferences): Settings {
        val default = Settings()
        return Settings(
            theme = Theme.entries.find { it.name == preferences[THEME] } ?: default.theme,
            fontSize = (preferences[FONT_SIZE] ?: default.fontSize).coerceIn(Settings.FONT_SIZES),
            typeface = NoteTypeface.entries.find { it.name == preferences[TYPEFACE] } ?: default.typeface,
            wrapLines = preferences[WRAP_LINES] ?: default.wrapLines,
            previews = preferences[PREVIEWS] ?: default.previews,
            density = ListDensity.entries.find { it.name == preferences[DENSITY] } ?: default.density,
            sortBy = SortBy.entries.find { it.name == preferences[SORT_BY] } ?: default.sortBy,
            ascending = preferences[ASCENDING] ?: default.ascending,
        )
    }

    private companion object {
        val THEME = stringPreferencesKey("theme")
        val FONT_SIZE = intPreferencesKey("font_size")
        val TYPEFACE = stringPreferencesKey("typeface")
        val WRAP_LINES = booleanPreferencesKey("wrap_lines")
        val PREVIEWS = booleanPreferencesKey("previews")
        val DENSITY = stringPreferencesKey("density")
        val SORT_BY = stringPreferencesKey("sort_by")
        val ASCENDING = booleanPreferencesKey("ascending")
    }
}
