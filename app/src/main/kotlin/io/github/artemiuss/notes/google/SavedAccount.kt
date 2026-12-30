package io.github.artemiuss.notes.google

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** The e-mail address of the account the user signed in with. */
class SavedAccount(private val store: DataStore<Preferences>) {
    suspend fun read(): String? = store.data.first()[EMAIL]

    /** For [GoogleTokens], which blocks anyway. */
    fun readBlocking(): String? = runBlocking { read() }

    suspend fun write(email: String?) {
        store.edit { if (email == null) it.remove(EMAIL) else it[EMAIL] = email }
    }

    private companion object {
        val EMAIL = stringPreferencesKey("google_account")
    }
}
