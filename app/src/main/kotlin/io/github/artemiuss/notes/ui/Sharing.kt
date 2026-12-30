package io.github.artemiuss.notes.ui

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Parcel
import android.os.TransactionTooLargeException
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ShareActivity
import io.github.artemiuss.notes.sync.Note
import kotlinx.coroutines.launch

// Texts that come from other apps and notes that go to them.

/** The name of the note for a shared text. Notes.create also cleans it like every other name. */
internal class SharedText(val name: String?, val text: String)

/**
 * Reads what another app has sent. Any app can send anything, so nothing here is certain: not that there is a text,
 * not its type, and not even that the extras can be read. Returns null if there is no text.
 */
internal fun sharedText(intent: Intent): SharedText? {
    if (intent.action != Intent.ACTION_SEND) return null
    fun extra(key: String): String? = try {
        intent.getCharSequenceExtra(key)?.toString()
    } catch (_: RuntimeException) {
        null   // the extras contain a class that this app does not have
    }
    // The editor and new notes work with LF.
    val text = extra(Intent.EXTRA_TEXT)?.replace("\r\n", "\n")?.takeIf { it.isNotBlank() } ?: return null
    return SharedText(extra(Intent.EXTRA_SUBJECT)?.let(::nameFrom), text)
}

/** A subject can be a whole paragraph. The length leaves room for what conflicts add to a name. */
private fun nameFrom(subject: String): String? {
    val line = subject.replace(Regex("\\s+"), " ").trim()
    val end = if (line.length > MAX_NAME && line[MAX_NAME - 1].isHighSurrogate()) MAX_NAME - 1 else MAX_NAME
    return line.take(end).trim().ifEmpty { null }
}

private const val MAX_NAME = 100

/** What the user sees of the note, or null if there is no text to see. */
internal fun EditorSession.shownText(): String? = when (val content = state.value.content) {
    EditorContent.Editable -> text
    is EditorContent.ReadOnly -> content.text
    EditorContent.Loading, EditorContent.Damaged, EditorContent.Missing -> null
}

internal fun AppModel.share(context: Context, note: Note) {
    viewModelScope.launch { share(context, note.name, editors.text(note)) }
}

/** Lets the user choose an app for the text. */
internal fun AppModel.share(context: Context, name: String, text: String?) {
    val problem = when {
        text == null -> R.string.message_failed
        text.isEmpty() -> R.string.share_empty
        else -> {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, name)
            // Sent back to this app, it would only make a second note.
            val chooser = Intent.createChooser(send, null)
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, ShareActivity::class.java)))
            if (sizeOf(send) > MAX_INTENT) R.string.share_too_long else startOther(context, chooser)
        }
    }
    if (problem != null) show(Message(problem))
}

/** Shows a web page or writes an e-mail. The caller has checked the address with [canOpen]. Returns the same as [startOther]. */
internal fun openAddress(context: Context, address: String): Int? =
    // Android compares schemes with the case of the letters, and people write Https.
    startOther(context, Intent(Intent.ACTION_VIEW, address.toUri().normalizeScheme()))

/** Starts a screen of another app. Returns the message for the user if that failed. */
internal fun startOther(context: Context, intent: Intent): Int? = try {
    context.startActivity(intent)
    null
} catch (_: ActivityNotFoundException) {
    R.string.message_failed
} catch (e: RuntimeException) {
    // The system was busy with other large intents.
    if (e.cause is TransactionTooLargeException) R.string.share_too_long else throw e
}

/**
 * All transactions of an app share 1 MB, and those that the system does not wait for, such as the start of the chosen
 * app, may use only half of it.
 */
private const val MAX_INTENT = 450_000

/** In bytes, with the copy of the text that Android adds to the intent when it is sent. */
private fun sizeOf(send: Intent): Int {
    val text = send.getCharSequenceExtra(Intent.EXTRA_TEXT)
    val parcel = Parcel.obtain()
    try {
        send.writeToParcel(parcel, 0)
        // Android 11 and newer write the copy in UTF-8, older versions with two bytes for a character.
        val copy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) text.toString().encodeToByteArray().size
        else 2 * (text?.length ?: 0)
        return parcel.dataSize() + copy
    } finally {
        parcel.recycle()
    }
}
