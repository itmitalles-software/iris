package io.wutz.apollo.ui.chat

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #589-followup — Queue prompts while the agent is running.
 *
 * Asserts the input-bar decision contract the backend relies on: a prompt sent
 * while the agent is typing or awaiting approval must be allowed (the gateway
 * queues it via prompt.submit's busy-input policy), and the placeholder should
 * signal "queued" when the user has text ready during a busy turn.
 */
class ChatInputPolicyTest {
    @Test
    fun canSend_requiresReadySessionForTextCommandsAndAttachments() {
        assertFalse(ChatInputPolicy.canSend("draft", emptyList(), true, false))
        assertFalse(ChatInputPolicy.canSend("/queue draft", emptyList(), true, false))
        assertFalse(ChatInputPolicy.canSend("", listOf(Any()), true, false))
        assertTrue(ChatInputPolicy.canSend("draft", emptyList(), true, true))
        assertTrue(ChatInputPolicy.canSend("", listOf(Any()), true, true))
    }

    @Test
    fun canSend_allowsRegularPromptWhileAgentTyping() {
        assertTrue(
            "regular prompt must be sendable while agent is typing",
            ChatInputPolicy.canSend("next task", emptyList(), isConnected = true, isSessionReady = true),
        )
    }

    @Test
    fun canSend_allowsRegularPromptWhileApprovalPending() {
        // Approval-pending surfaces as isAgentTyping=false in this client, but
        // the gateway still queues the prompt.submit — connection + non-empty
        // text are the only gates, so it must be allowed.
        assertTrue(
            "regular prompt must be sendable while an approval is pending",
            ChatInputPolicy.canSend("yes, proceed", emptyList(), isConnected = true, isSessionReady = true),
        )
    }

    @Test
    fun canSend_blocksWhenDisconnected() {
        assertFalse(
            "no sends while disconnected",
            ChatInputPolicy.canSend("next task", emptyList(), isConnected = false, isSessionReady = true),
        )
    }

    @Test
    fun canSend_blocksWhenInputEmptyAndNoAttachments() {
        assertFalse(
            "empty input with no attachments must not enable send",
            ChatInputPolicy.canSend("", emptyList(), isConnected = true, isSessionReady = true),
        )
    }

    @Test
    fun canSend_allowsAttachmentWithEmptyText() {
        assertTrue(
            "a pending attachment enables send even with empty text",
            ChatInputPolicy.canSend("", listOf("att"), isConnected = true, isSessionReady = true),
        )
    }

    @Test
    fun showQueuePlaceholder_trueWhenTypingAndHasText() {
        assertTrue(
            "placeholder should read 'queued' while typing with text present",
            ChatInputPolicy.showQueuePlaceholder("next task", isAgentTyping = true),
        )
    }

    @Test
    fun showQueuePlaceholder_falseWhenTypingButNoText() {
        assertFalse(
            "plain 'waiting' hint when typing but input empty",
            ChatInputPolicy.showQueuePlaceholder("", isAgentTyping = true),
        )
    }

    @Test
    fun showQueuePlaceholder_falseWhenIdle() {
        assertFalse(
            "no 'queued' hint when the agent is idle",
            ChatInputPolicy.showQueuePlaceholder("next task", isAgentTyping = false),
        )
    }

    @Test
    fun slashCommandStillRoutesThroughSendPath() {
        // Slash commands were already allowed mid-turn; ensure the policy does
        // not regress that by blocking a non-blank slash command.
        assertTrue(
            "/stop must remain sendable while typing",
            ChatInputPolicy.canSend("/stop", emptyList(), isConnected = true, isSessionReady = true),
        )
    }

    @Test
    fun commandFieldValue_placesCursorAtEnd() {
        val cmd = "/help"
        val value = ChatInputPolicy.commandFieldValue(cmd)
        assertEquals("command text must be preserved", cmd, value.text)
        assertEquals("cursor must be at the end, not the middle", cmd.length, value.selection.start)
        assertEquals("selection must be collapsed at the end", cmd.length, value.selection.end)
    }

    @Test
    fun commandFieldValue_endSelectionOnPrefixReplacement() {
        // Regression guard for issue #599: inserting /help over an existing /h
        // prefix must not leave the cursor at position 2 (middle of the text).
        val value = ChatInputPolicy.commandFieldValue("/help")
        assertTrue("cursor must be past the shared /h prefix", value.selection.start > 2)
    }

    @Test
    fun restoreRejectedText_preservesNewerDraft() {
        val value =
            ChatInputPolicy.restoreRejectedText(
                rejectedText = "rejected prompt",
                current = TextFieldValue("new draft"),
            )

        assertEquals("rejected prompt\nnew draft", value.text)
        assertEquals(value.text.length, value.selection.end)
    }

    // ── Slash suggestion ranking (issue #865) ───────────────────────────────

    @Test
    fun sortSlashSuggestions_mostUsedFirst_tiesKeepCatalogOrder() {
        val commands = listOf("/help", "/model", "/new", "/stop")
        val usage = mapOf("/stop" to 5, "/model" to 2)

        assertEquals(
            "most-used must surface first; equal counts keep catalog order",
            listOf("/stop", "/model", "/help", "/new"),
            ChatInputPolicy.sortSlashSuggestions(commands, usage),
        )
    }

    @Test
    fun sortSlashSuggestions_noUsage_keepsCatalogOrder() {
        val commands = listOf("/help", "/model", "/new")
        assertEquals(
            "no history must fall back to catalog order unchanged",
            commands,
            ChatInputPolicy.sortSlashSuggestions(commands, emptyMap()),
        )
    }

    @Test
    fun sortSlashSuggestions_lookupIsCaseInsensitive() {
        // Stored keys are always lowercase (normalized at dispatch time), but
        // the lookup lowercases the catalog name so a mismatched case can
        // never break the ranking.
        val commands = listOf("/model", "/new")
        assertEquals(
            listOf("/model", "/new"),
            ChatInputPolicy.sortSlashSuggestions(commands, mapOf("/MODEL" to 3)),
        )
    }

    @Test
    fun extractMentionQuery_variousPositions() {
        assertEquals("res", ChatInputPolicy.extractMentionQuery("@res", 4))
        assertEquals("scout", ChatInputPolicy.extractMentionQuery("hey @scout", 10))
        assertEquals("", ChatInputPolicy.extractMentionQuery("ask @", 5))
        org.junit.Assert.assertNull(ChatInputPolicy.extractMentionQuery("test@example.com", 16))
        org.junit.Assert.assertNull(ChatInputPolicy.extractMentionQuery("hello world", 5))
        org.junit.Assert.assertNull(ChatInputPolicy.extractMentionQuery("@bot with spaces", 15))
    }

    @Test
    fun applyMention_insertsHandleAndAdvancesCursor() {
        val initial =
            TextFieldValue(
                "ask @sc",
                selection =
                    androidx.compose.ui.text
                        .TextRange(7),
            )
        val updated = ChatInputPolicy.applyMention(initial, "scout")
        assertEquals("ask @scout ", updated.text)
        assertEquals(11, updated.selection.end)
    }

    @Test
    fun catalogCommandNames_skipsEmptyPairsAndBlankNames() {
        val names =
            ChatInputPolicy.catalogCommandNames(
                listOf(listOf("/help", "Show help"), emptyList(), listOf(""), listOf("/model")),
            )

        assertEquals(listOf("/help", "/model"), names)
    }

    @Test
    fun extractAtToken_findsTheWholeTokenAroundTheCursor() {
        val text = "see @file:src/a.kt now"
        val atEnd = ChatInputPolicy.extractAtToken(text, TextRange(18))
        assertEquals(ChatInputPolicy.AtToken(4, 18, "@file:src/a.kt"), atEnd)
        // A cursor in the middle still returns the whole word, so a completion replaces all of it.
        assertEquals("@file:src/a.kt", ChatInputPolicy.extractAtToken(text, TextRange(10))?.word)
        assertEquals("@", ChatInputPolicy.extractAtToken("@", TextRange(1))?.word)
        assertEquals("@diff", ChatInputPolicy.extractAtToken("@diff", TextRange(5))?.word)
    }

    @Test
    fun extractAtToken_ignoresEmailsPlainWordsAndCursorsOutsideTheToken() {
        org.junit.Assert.assertNull(ChatInputPolicy.extractAtToken("mail me@host.de", TextRange(15)))
        org.junit.Assert.assertNull(ChatInputPolicy.extractAtToken("no token here", TextRange(5)))
        org.junit.Assert.assertNull(ChatInputPolicy.extractAtToken("", TextRange(0)))
        // Cursor right before the @, and after the token plus a space: not inside any token.
        org.junit.Assert.assertNull(ChatInputPolicy.extractAtToken("a @b", TextRange(2)))
        org.junit.Assert.assertNull(ChatInputPolicy.extractAtToken("a @b ", TextRange(5)))
        // A range selection and an out-of-range cursor never produce a token.
        org.junit.Assert.assertNull(ChatInputPolicy.extractAtToken("@file:a", TextRange(1, 4)))
        org.junit.Assert.assertNull(ChatInputPolicy.extractAtToken("@a", TextRange(9)))
    }

    @Test
    fun extractAtToken_handlesTokensAfterNewlinesAndUnicode() {
        val text = "first line\n@folder:src/ü"
        assertEquals("@folder:src/ü", ChatInputPolicy.extractAtToken(text, TextRange(text.length))?.word)
    }

    @Test
    fun atInsertion_addsASpaceOnlyToFinishedReferences() {
        assertEquals("@diff ", ChatInputPolicy.atInsertion("@diff", ""))
        assertEquals("@file:src/a.kt ", ChatInputPolicy.atInsertion("@file:src/a.kt", ""))
        // Continuations keep the cursor inside the token so the next query refines them.
        assertEquals("@file:", ChatInputPolicy.atInsertion("@file:", ""))
        assertEquals("@folder:src/", ChatInputPolicy.atInsertion("@folder:src/", ""))
        // Whitespace already follows: never add a second one.
        assertEquals("@diff", ChatInputPolicy.atInsertion("@diff", " and more"))
        assertEquals("@diff", ChatInputPolicy.atInsertion("@diff", "\nnext"))
    }

    @Test
    fun applyAtCompletion_replacesOnlyTheTokenAndPlacesTheCursorBehindIt() {
        val text = "compare @fi with @git:main please"
        val current = TextFieldValue(text, TextRange(11))
        val token = requireNotNull(ChatInputPolicy.extractAtToken(text, current.selection))
        val updated = ChatInputPolicy.applyAtCompletion(current, token, "@file:src/a.kt")
        assertEquals("compare @file:src/a.kt with @git:main please", updated.text)
        // The existing space after the token is reused, the cursor sits right behind the reference.
        assertEquals(22, updated.selection.start)
        assertEquals(22, updated.selection.end)
    }

    @Test
    fun applyAtCompletion_atEndOfTextAppendsOneSpace() {
        val current = TextFieldValue("look at @di", TextRange(11))
        val token = requireNotNull(ChatInputPolicy.extractAtToken(current.text, current.selection))
        val updated = ChatInputPolicy.applyAtCompletion(current, token, "@diff")
        assertEquals("look at @diff ", updated.text)
        assertEquals(14, updated.selection.end)
    }

    @Test
    fun applyAtCompletion_ignoresAStaleToken() {
        val current = TextFieldValue("short", TextRange(5))
        val stale = ChatInputPolicy.AtToken(start = 2, end = 40, word = "@x")
        assertEquals(current, ChatInputPolicy.applyAtCompletion(current, stale, "@diff"))
    }

    @Test
    fun quoteAtCompletion_quotesValuesTheWayHermesReadsThemBack() {
        assertEquals("@file:src/a.kt", ChatInputPolicy.quoteAtCompletion("@file:src/a.kt"))
        assertEquals("@diff", ChatInputPolicy.quoteAtCompletion("@diff"))
        assertEquals("@file:", ChatInputPolicy.quoteAtCompletion("@file:"))
        assertEquals("@file:`my file.txt`", ChatInputPolicy.quoteAtCompletion("@file:my file.txt"))
        assertEquals("@file:\"it`s here.txt\"", ChatInputPolicy.quoteAtCompletion("@file:it`s here.txt"))
        assertEquals("@file:`a (1).txt`", ChatInputPolicy.quoteAtCompletion("@file:a (1).txt"))
        // Already quoted values and values that contain every quote kind are left alone.
        assertEquals("@file:\"my file.txt\"", ChatInputPolicy.quoteAtCompletion("@file:\"my file.txt\""))
        assertEquals("@file:a \"b\" 'c' `d`", ChatInputPolicy.quoteAtCompletion("@file:a \"b\" 'c' `d`"))
        assertEquals("@scout", ChatInputPolicy.quoteAtCompletion("@scout"))
    }

    @Test
    fun atInsertion_quotesFinishedReferencesWithSpacesAndAddsTheTrailingSpace() {
        assertEquals("@file:`my file.txt` ", ChatInputPolicy.atInsertion("@file:my file.txt", ""))
        assertEquals("@file:`my file.txt`", ChatInputPolicy.atInsertion("@file:my file.txt", " tail"))
    }
}
