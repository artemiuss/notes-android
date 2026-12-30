package io.github.artemiuss.notes.widget

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.first

/** If the file is damaged, the widgets ask for a note again. */
private val Context.widgetStore: DataStore<Preferences> by preferencesDataStore(
    name = "widgets",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** Which widget shows which note. Android numbers the widgets. The methods that change something return false if it cannot be stored. */
internal class WidgetNotes(context: Context) {
    private val store = context.applicationContext.widgetStore

    /** The ID of the note, or null if none was chosen. */
    @Throws(IOException::class)
    suspend fun of(widget: Int): String? = store.data.first()[key(widget)]

    suspend fun set(widget: Int, noteId: String): Boolean = change { it[key(widget)] = noteId }

    suspend fun remove(widgets: IntArray): Boolean = change { for (widget in widgets) it.remove(key(widget)) }

    /** Android has given the widgets [old] the numbers [new]. A number can be in both. */
    suspend fun renumber(old: IntArray, new: IntArray): Boolean = change { stored ->
        val notes = old.map { stored[key(it)] }
        for (widget in old) stored.remove(key(widget))
        for ((widget, note) in new.zip(notes)) if (note != null) stored[key(widget)] = note
    }

    suspend fun follow(oldId: String, newId: String): Boolean = change { stored ->
        for ((key, value) in stored.asMap()) if (value == oldId) stored[stringPreferencesKey(key.name)] = newId
    }

    private suspend fun change(change: (MutablePreferences) -> Unit): Boolean = try {
        store.edit { change(it) }
        true
    } catch (_: IOException) {
        false
    }

    private fun key(widget: Int) = stringPreferencesKey("note_$widget")
}
