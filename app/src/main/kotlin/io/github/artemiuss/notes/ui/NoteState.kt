package io.github.artemiuss.notes.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note

/** The state of a note: an icon, and words if it is not [isQuiet]. */
enum class NoteState(@param:DrawableRes val icon: Int, @param:StringRes val text: Int, val style: Style = Style.PLAIN) {
    SYNCED(R.drawable.ic_synced, R.string.state_synced),
    WAITING(R.drawable.ic_waiting, R.string.state_waiting),

    /** No folder is selected, so nothing waits for an upload. */
    ONLY_ON_PHONE(R.drawable.ic_phone, R.string.state_only_on_phone),
    CONFLICT_PHONE(R.drawable.ic_conflict, R.string.state_conflict_phone, Style.NOTICE),
    CONFLICT_DRIVE(R.drawable.ic_conflict, R.string.state_conflict_drive, Style.NOTICE),
    RECOVERED(R.drawable.ic_recovered, R.string.state_recovered, Style.NOTICE),
    NOT_IN_DRIVE(R.drawable.ic_missing, R.string.state_not_in_drive, Style.PROBLEM),
    REMOVAL_ASKED(R.drawable.ic_removal, R.string.state_removal_asked, Style.PROBLEM),
    REMOVAL_APPROVED(R.drawable.ic_removal, R.string.state_removal_approved),
    DAMAGED(R.drawable.ic_damaged, R.string.state_damaged, Style.PROBLEM),
    ;

    enum class Style { PLAIN, NOTICE, PROBLEM }
}

fun Note.state(hasFolder: Boolean, damaged: Boolean = false): NoteState {
    val base = link?.base
    return when {
        damaged -> NoteState.DAMAGED
        mark == Mark.CONFLICT_PHONE -> NoteState.CONFLICT_PHONE
        mark == Mark.CONFLICT_DRIVE -> NoteState.CONFLICT_DRIVE
        mark == Mark.RECOVERED -> NoteState.RECOVERED
        mark == Mark.NOT_IN_DRIVE -> NoteState.NOT_IN_DRIVE
        mark == Mark.REMOVAL_ASKED -> NoteState.REMOVAL_ASKED
        mark == Mark.REMOVAL_APPROVED -> NoteState.REMOVAL_APPROVED
        !hasFolder -> NoteState.ONLY_ON_PHONE
        base != null && pending == null && base.text == text && base.name == name -> NoteState.SYNCED
        else -> NoteState.WAITING
    }
}

/** Nothing that the user would have to know about or do. The list shows only the icon. */
val NoteState.isQuiet: Boolean
    get() = this == NoteState.SYNCED || this == NoteState.WAITING || this == NoteState.ONLY_ON_PHONE

/** Counted in the badge and listed on the sync screen. */
val Note.needsAttention: Boolean get() = mark != null && mark != Mark.REMOVAL_APPROVED
