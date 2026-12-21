package io.wutz.apollo.ui.chat.components

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.wutz.apollo.ui.chat.ChatInputPolicy

/** Apply an intentional external draft replacement, never a value mirror during ordinary typing. */
internal fun TextFieldState.replaceComposerDraft(text: String) {
    val replacement = ChatInputPolicy.commandFieldValue(text)
    edit {
        replace(0, length, replacement.text)
        selection = replacement.selection
    }
}

/** Recheck the live draft when a rejected send is returned; it may have changed since dispatch. */
internal fun TextFieldState.restoreRejectedComposerDraft(rejectedText: String) {
    val current = TextFieldValue(text.toString(), selection)
    val restored = ChatInputPolicy.restoreRejectedText(rejectedText, current)
    edit {
        replace(0, length, restored.text)
        selection = restored.selection
    }
}

/** Speech results arrive asynchronously: append to the draft as it exists at result time. */
internal fun TextFieldState.appendSpeechComposerDraft(spokenText: String) {
    if (spokenText.isBlank()) return
    val current = text.toString()
    replaceComposerDraft(if (current.isBlank()) spokenText else "$current $spokenText")
}

/**
 * Accept an `@` completion: only the token under the cursor is replaced (the rest of the draft and the IME's
 * composing region elsewhere stay untouched) and the cursor lands behind the inserted reference.
 */
internal fun TextFieldState.applyAtCompletion(completion: String) {
    val token = ChatInputPolicy.extractAtToken(text.toString(), selection) ?: return
    val inserted = ChatInputPolicy.atInsertion(completion, text.substring(token.end))
    edit {
        replace(token.start, token.end, inserted)
        selection = TextRange(token.start + inserted.length)
    }
}
