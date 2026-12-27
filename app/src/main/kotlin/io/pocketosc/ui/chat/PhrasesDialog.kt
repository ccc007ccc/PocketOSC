package io.pocketosc.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.pocketosc.R
import io.pocketosc.ui.PocketAlert
import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.EDITOR_LIMIT
import io.pocketosc.chat.PhraseStore
import io.pocketosc.ui.ActionRow
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.Group
import io.pocketosc.ui.Note
import io.pocketosc.ui.Panel
import io.pocketosc.ui.PocketSheet
import io.pocketosc.ui.PrimaryAction
import io.pocketosc.ui.RowDivider
import io.pocketosc.ui.StatusNote

@Composable
internal fun PhrasesDialog(phrases: PhraseStore, close: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf(phrases.items.isEmpty()) }
    var original by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    fun edit(value: String?) {
        original = value
        draft = value.orEmpty()
        editing = true
    }
    fun leave() {
        if (editing && phrases.items.isNotEmpty()) editing = false else close()
    }
    val title = when {
        !editing -> R.string.chat_phrase
        original == null -> R.string.chat_add_phrase
        else -> R.string.phrase_edit
    }
    PocketSheet(stringResource(title), ::leave) {
        if (editing) {
            val issue = phrases.problem(original, draft)
            val missing = original != null && original !in phrases.items
            Panel {
                OutlinedTextField(draft, { if (it.length <= EDITOR_LIMIT) draft = it }, Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium, label = { Text(stringResource(R.string.phrase_content)) },
                    minLines = 2, maxLines = 5, isError = draft.isNotBlank() && issue.isNotEmpty())
                when {
                    missing -> Note(stringResource(R.string.phrase_gone), true)
                    draft.isNotBlank() && issue.isNotEmpty() -> StatusNote(issue, true)
                    else -> Note("${draft.trim().length} / $CHAT_LIMIT")
                }
            }
            PrimaryAction(stringResource(R.string.phrase_save), enabled = !missing && issue.isEmpty(), icon = Glyph.Check) {
                if (phrases.save(original, draft)) editing = false
            }
            if (original != null && !missing) TextButton(onClick = { remove = true }, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.phrase_delete), color = MaterialTheme.colorScheme.error)
            }
        } else {
            PrimaryAction(stringResource(R.string.chat_add_phrase), enabled = phrases.items.size < PhraseStore.LIMIT,
                icon = Glyph.Add) { edit(null) }
            if (phrases.items.isNotEmpty()) Group {
                for ((i, phrase) in phrases.items.withIndex()) {
                    if (i > 0) RowDivider()
                    ActionRow(phrase, onClick = { edit(phrase) })
                }
            }
            Note("${phrases.items.size} / ${PhraseStore.LIMIT}")
        }
        Note(stringResource(R.string.phrase_detail))
    }
    if (remove) PocketAlert(onDismissRequest = { remove = false },
        title = { Text(stringResource(R.string.phrase_delete)) },
        text = { Text(original.orEmpty()) }, confirmButton = {
            TextButton(onClick = { original?.let(phrases::remove); remove = false; editing = false }) {
                Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
            }
        }, dismissButton = { TextButton(onClick = { remove = false }) { Text(stringResource(R.string.action_cancel)) } })
}
