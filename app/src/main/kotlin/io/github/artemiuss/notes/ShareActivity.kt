package io.github.artemiuss.notes

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import io.github.artemiuss.notes.ui.Editors
import io.github.artemiuss.notes.ui.sharedText

/**
 * The entry in Android's share sheet. Saves the text as a new note and lets [MainActivity] open it.
 *
 * It shows nothing and ends at once, so the text is saved exactly once: there is no activity left that Android could
 * create again with the same intent. MainActivity never looks at an intent. This activity runs in the task of the app
 * that shares, while the notes stay in their own task, so there are never two of their editors.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents) {
            val shared = sharedText(intent)
            if (shared == null) {
                Toast.makeText(this, R.string.received_empty, Toast.LENGTH_LONG).show()
                return
            }
            val app = application as App
            Editors.of(app).receive(shared.name ?: getString(R.string.new_note_name), shared.text) {
                Toast.makeText(app, R.string.received_not_saved, Toast.LENGTH_LONG).show()
            }
        }
        // The same intent as from the launcher, so that Android recognises the task.
        startActivity(
            Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}
