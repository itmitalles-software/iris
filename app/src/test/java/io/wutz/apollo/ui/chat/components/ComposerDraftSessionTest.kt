package io.wutz.apollo.ui.chat.components

import io.wutz.apollo.data.local.ComposerDraftStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerDraftSessionTest {
    private val stored = HashMap<String, String>()
    private var loadGate: CompletableDeferred<Unit>? = null
    private val storage =
        object : ComposerDraftStorage {
            override suspend fun load(key: String): String? {
                loadGate?.await()
                return stored[key]
            }

            override fun save(
                key: String,
                text: String,
            ) {
                if (text.isBlank()) stored.remove(key) else stored[key] = text
            }

            override fun remove(key: String) {
                stored.remove(key)
            }
        }
    private var composer = ""
    private val session = ComposerDraftSession(storage, { composer }, { composer = it })

    @Test
    fun switchingChatsParksAndRestoresDrafts() =
        runTest {
            stored["scope|B"] = "draft for B"
            session.onChat(1, "A", "scope")
            composer = "typed in A"
            session.onChat(2, "B", "scope")
            assertEquals("typed in A", stored["scope|A"])
            assertEquals("draft for B", composer)

            session.onChat(3, "A", "scope")
            assertEquals("typed in A", composer)
            assertEquals("draft for B", stored["scope|B"])
        }

    @Test
    fun aRestoredDraftKeepsExistingTextAfterIt() =
        runTest {
            stored["scope|A"] = "old draft"
            composer = "shared text"
            session.onChat(1, "A", "scope")
            assertEquals("old draft\n\nshared text", composer)
        }

    @Test
    fun newChatKeepsItsDraftUntilTheFirstSendThenMovesToTheSession() =
        runTest {
            session.onChat(1, null, "scope")
            composer = "hello"
            session.persist(composer)
            assertEquals("hello", stored["scope|$NEW_CHAT_DRAFT_KEY"])

            composer = ""
            session.onSendAccepted()
            assertNull(stored["scope|$NEW_CHAT_DRAFT_KEY"])

            // Typed before the screen learned that the chat is a conversation now: the text moves along.
            composer = "follow"
            session.persist(composer)
            session.onChat(1, "S", "scope")
            assertEquals("follow", composer)
            assertNull(stored["scope|$NEW_CHAT_DRAFT_KEY"])
            assertEquals("follow", stored["scope|S"])

            composer = "follow-up"
            session.persist(composer)
            assertEquals("follow-up", stored["scope|S"])
        }

    @Test
    fun aLoadCancelledByTheNextGenerationIsRepeated() =
        runTest {
            stored["scope|$NEW_CHAT_DRAFT_KEY"] = "typed yesterday"
            loadGate = CompletableDeferred()
            // App start: the screen loads the draft, then the app opens its own new chat (#224).
            val firstLoad = launch { session.onChat(0, null, "scope") }
            runCurrent()
            firstLoad.cancel()
            loadGate = null

            session.onChat(1, null, "scope")
            assertEquals("typed yesterday", composer)

            composer = "typed today"
            session.persist(composer)
            assertEquals("typed today", stored["scope|$NEW_CHAT_DRAFT_KEY"])
        }

    @Test
    fun aMessageSentBeforeTheDraftLoadedKeepsThatDraftForTheNextNewChat() =
        runTest {
            stored["scope|$NEW_CHAT_DRAFT_KEY"] = "typed yesterday"
            loadGate = CompletableDeferred()
            val firstLoad = launch { session.onChat(1, null, "scope") }
            runCurrent()
            firstLoad.cancel()

            session.onSendAccepted()
            composer = "follow-up"
            session.onChat(1, "S", "scope")
            assertEquals("typed yesterday", stored["scope|$NEW_CHAT_DRAFT_KEY"])
            assertEquals("follow-up", stored["scope|S"])
        }

    @Test
    fun otherScopeIsAnotherDraft() =
        runTest {
            session.onChat(1, "A", "server1")
            composer = "one"
            session.onChat(1, "A", "server2")
            assertEquals("one", stored["server1|A"])
            assertEquals("", composer)
        }

    @Test
    fun noScopeMeansNothingIsStored() =
        runTest {
            session.onChat(1, "A", null)
            composer = "text"
            session.persist(composer)
            assertEquals(emptyMap<String, String>(), stored)
        }
}
