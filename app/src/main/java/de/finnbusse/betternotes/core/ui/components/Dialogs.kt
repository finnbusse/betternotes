package de.finnbusse.betternotes.core.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.theme.BnTheme

/** Borderless single-line text field on a card-toned pill (no outline, no floating label). */
@Composable
fun BnTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    onDone: (() -> Unit)? = null,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = if (placeholder != null) {
            { FieldPlaceholder(placeholder, MaterialTheme.typography.bodyLarge) }
        } else {
            null
        },
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (onDone != null) onDone() else defaultKeyboardAction(ImeAction.Done) }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = BnTheme.card,
            unfocusedContainerColor = BnTheme.card,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
    )
}

/** The words in a field that is still empty: they begin behind the cursor, which would cover their first letter. */
@Composable
fun FieldPlaceholder(text: String, style: TextStyle, color: Color = Color.Unspecified, maxLines: Int = 1) =
    Text(text, Modifier.padding(start = 2.dp), color, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/** Short text input (names, titles): serif headline on the pane, the field focused with its text selected. */
@Composable
fun BnTextInputDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    placeholder: String? = null,
    allowEmpty: Boolean = false,
    /** Why the text cannot be taken, said under the field; null when it can. */
    problem: @Composable (String) -> String? = { null },
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) {
    var value by remember(initial) { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    val wrong = problem(value.text.trim())
    val valid = (allowEmpty || value.text.isNotBlank()) && wrong == null
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.pane,
        tonalElevation = 0.dp,
        title = { Text(title, style = BnTheme.type.headlineSerif) },
        text = {
            Column {
                BnTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier.focusRequester(focus),
                    placeholder = placeholder,
                    onDone = { if (valid) onConfirm(value.text.trim()) },
                )
                val said = remember { arrayOf("") }
                if (wrong != null) said[0] = wrong
                val motion = MaterialTheme.motionScheme
                AnimatedVisibility(
                    wrong != null,
                    enter = expandVertically(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec()),
                    exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                ) {
                    Text(said[0], Modifier.padding(start = 16.dp, top = 6.dp), MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                extra?.invoke(this)
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(value.text.trim()) }, enabled = valid, shapes = ButtonDefaults.shapes()) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Confirmation dialog; without a [message] the question says it all. [destructive] fills the confirm button with the error colour (the only
 * place it is used); otherwise it is the ink-filled main action.
 */
@Composable
fun BnConfirmDialog(
    title: String,
    message: String?,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.pane,
        tonalElevation = 0.dp,
        title = { Text(title, style = BnTheme.type.headlineSerif) },
        text = message?.let { { Text(it, style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Heading), color = scheme.onSurfaceVariant) } },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shapes = ButtonDefaults.shapes(),
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) } },
    )
}
