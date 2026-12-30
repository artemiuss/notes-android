package io.github.artemiuss.notes

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.artemiuss.notes.ui.NotesApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as App
        val screenLock = PhoneScreenLock(this, app.lock::answered)
        setContent { NotesApp(app, app.settings, app.lock, screenLock) }
    }

    /** Coming back to the app also shows what has changed in Drive. */
    override fun onStart() {
        super.onStart()
        val app = application as App
        app.sync.syncNow()
        app.updates.appOpened()
    }
}
