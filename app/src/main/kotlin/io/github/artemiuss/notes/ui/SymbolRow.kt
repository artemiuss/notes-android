package io.github.artemiuss.notes.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import io.github.artemiuss.notes.R

private class SymbolButton(
    val symbol: Symbol,
    @param:StringRes val description: Int,
    val sign: String = "",
    @param:DrawableRes val icon: Int? = null,
    val style: TextStyle = TextStyle(),
)

/** The most useful ones come first: a phone shows about eight of them without scrolling. */
private val BUTTONS = listOf(
    SymbolButton(Symbol.TASK, R.string.symbol_task, "[ ]"),
    SymbolButton(Symbol.LIST, R.string.symbol_list, "-"),
    SymbolButton(Symbol.HEADING, R.string.symbol_heading, "#"),
    SymbolButton(Symbol.OUTDENT, R.string.symbol_outdent, icon = R.drawable.ic_outdent),
    SymbolButton(Symbol.INDENT, R.string.symbol_indent, icon = R.drawable.ic_indent),
    SymbolButton(Symbol.BOLD, R.string.symbol_bold, "B", style = TextStyle(fontWeight = FontWeight.Bold)),
    SymbolButton(Symbol.ITALIC, R.string.symbol_italic, "I", style = TextStyle(fontStyle = FontStyle.Italic)),
    SymbolButton(Symbol.CODE, R.string.symbol_code, "</>"),
    SymbolButton(Symbol.QUOTE, R.string.symbol_quote, ">"),
    SymbolButton(Symbol.LINK, R.string.symbol_link, "[ ]( )"),
    SymbolButton(Symbol.STRIKE, R.string.symbol_strike, "S", style = TextStyle(textDecoration = TextDecoration.LineThrough)),
)

/** Markdown characters that are hard to reach on the keyboard of a phone. */
@Composable
internal fun SymbolRow(tools: NoteTools) = Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        for (button in BUTTONS) {
            val description = stringResource(button.description)
            val use = { tools.field?.use(button.symbol) ?: Unit }
            if (button.icon != null) IconAction(button.icon, description, use)
            else IconButton(use, Modifier.semantics { contentDescription = description }) {
                Text(
                    button.sign,
                    Modifier.clearAndSetSemantics {},
                    fontFamily = FontFamily.Monospace,
                    fontSize = if (button.sign.length > 3) 12.sp else 17.sp,
                    maxLines = 1,
                    softWrap = false,
                    // In Arabic and Hebrew, Android would turn the brackets around.
                    style = button.style.copy(textDirection = TextDirection.Ltr),
                )
            }
        }
    }
}
