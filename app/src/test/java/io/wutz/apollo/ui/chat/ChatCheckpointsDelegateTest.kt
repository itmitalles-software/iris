package io.wutz.apollo.ui.chat

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.wutz.apollo.R
import io.wutz.apollo.data.ws.CheckpointRepository
import io.wutz.apollo.data.ws.CheckpointResult
import io.wutz.apollo.data.ws.contract.RollbackCheckpointWire
import io.wutz.apollo.data.ws.contract.RollbackDiffResult
import io.wutz.apollo.data.ws.contract.RollbackListResult
import io.wutz.apollo.data.ws.contract.RollbackRestoreResult
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatCheckpointsDelegateTest {
    private val dispatcher = StandardTestDispatcher()
    private val testScope = TestScope(dispatcher)
    private val repo = mockk<CheckpointRepository>()
    private var sessionId: String? = "sess-1"

    private lateinit var delegate: ChatCheckpointsDelegate

    private val newest =
        RollbackCheckpointWire("c924d6ab1308fcac", "2026-12-21T04:55:02+01:00", "add parameter to greet()")
    private val oldest =
        RollbackCheckpointWire("a65f458b4d334018", "2026-12-21T04:54:45+01:00", "before refactor of greet()")

    @Before
    fun setup() {
        sessionId = "sess-1"
        coEvery { repo.list(any()) } returns
            CheckpointResult.Success(RollbackListResult(enabled = true, checkpoints = listOf(newest, oldest)))
        coEvery { repo.diff(any(), any()) } returns
            CheckpointResult.Success(
                RollbackDiffResult(
                    stat = CheckpointFixtures.stat("diff_two_files"),
                    diff = CheckpointFixtures.diff("diff_two_files"),
                ),
            )
        coEvery { repo.restore(any(), any(), any()) } returns
            CheckpointResult.Success(CheckpointFixtures.decode<RollbackRestoreResult>("restore_all"))
        delegate =
            ChatCheckpointsDelegate(
                scope = testScope,
                ioDispatcher = dispatcher,
                computeDispatcher = dispatcher,
                repository = repo,
                runtimeSessionId = { sessionId },
            )
    }

    private fun TestScope.openAndSelectOldest(): CheckpointItem {
        delegate.show()
        advanceUntilIdle()
        val item =
            delegate.uiState.value.items
                .last()
        delegate.select(item)
        advanceUntilIdle()
        return item
    }

    // ── list ──

    @Test
    fun `initially closed and idle`() {
        val state = delegate.uiState.value
        assertFalse(state.isVisible)
        assertEquals(CheckpointsPhase.Initial, state.phase)
        assertFalse(state.unsupported)
    }

    @Test
    fun `show without a session explains instead of calling the gateway`() =
        testScope.runTest {
            sessionId = null

            delegate.show()
            advanceUntilIdle()

            assertEquals(CheckpointsPhase.NoSession, delegate.uiState.value.phase)
            coVerify(exactly = 0) { repo.list(any()) }
        }

    @Test
    fun `show loads the checkpoints of the active session`() =
        testScope.runTest {
            delegate.show()
            assertEquals(CheckpointsPhase.Loading, delegate.uiState.value.phase)
            advanceUntilIdle()

            val state = delegate.uiState.value
            assertEquals(CheckpointsPhase.Loaded, state.phase)
            val messages = state.items.map { it.message }
            assertEquals(listOf("add parameter to greet()", "before refactor of greet()"), messages)
            assertEquals("c924d6ab", state.items[0].shortHash)
            assertNotNull(state.items[0].timestampMillis)
            coVerify(exactly = 1) { repo.list("sess-1") }
        }

    @Test
    fun `checkpointing switched off is its own state and not an error`() =
        testScope.runTest {
            coEvery { repo.list(any()) } returns CheckpointResult.Success(CheckpointFixtures.decode("list_disabled"))

            delegate.show()
            advanceUntilIdle()

            assertEquals(CheckpointsPhase.Disabled, delegate.uiState.value.phase)
            assertTrue(
                delegate.uiState.value.items
                    .isEmpty(),
            )
            assertFalse(delegate.uiState.value.unsupported)
        }

    @Test
    fun `an enabled server without checkpoints shows an empty loaded list`() =
        testScope.runTest {
            coEvery { repo.list(any()) } returns CheckpointResult.Success(RollbackListResult(enabled = true))

            delegate.show()
            advanceUntilIdle()

            assertEquals(CheckpointsPhase.Loaded, delegate.uiState.value.phase)
            assertTrue(
                delegate.uiState.value.items
                    .isEmpty(),
            )
        }

    @Test
    fun `method not found marks the server unsupported so the menu entry disappears`() =
        testScope.runTest {
            coEvery { repo.list(any()) } returns CheckpointResult.Unsupported

            delegate.show()
            advanceUntilIdle()

            assertEquals(CheckpointsPhase.Unsupported, delegate.uiState.value.phase)
            assertTrue(delegate.uiState.value.unsupported)
        }

    @Test
    fun `a new session keeps the unsupported verdict but a new server forgets it`() =
        testScope.runTest {
            coEvery { repo.list(any()) } returns CheckpointResult.Unsupported
            delegate.show()
            advanceUntilIdle()

            delegate.onActiveSessionChanged(serverChanged = false)
            assertTrue(delegate.uiState.value.unsupported)
            assertFalse(delegate.uiState.value.isVisible)

            delegate.onActiveSessionChanged(serverChanged = true)
            assertFalse(delegate.uiState.value.unsupported)
        }

    @Test
    fun `a gateway failure is shown with its detail and can be retried`() =
        testScope.runTest {
            coEvery { repo.list(any()) } returnsMany
                listOf(
                    CheckpointResult.Failure(5020, "boom"),
                    CheckpointResult.Success(RollbackListResult(enabled = true, checkpoints = listOf(newest))),
                )

            delegate.show()
            advanceUntilIdle()
            val error = delegate.uiState.value.phase as CheckpointsPhase.Error
            assertEquals(UiText.res(R.string.checkpoints_err_with_detail, "boom"), error.message)

            delegate.refresh()
            advanceUntilIdle()
            assertEquals(CheckpointsPhase.Loaded, delegate.uiState.value.phase)
        }

    @Test
    fun `a vanished session gets its own wording`() =
        testScope.runTest {
            coEvery { repo.list(any()) } returns CheckpointResult.Failure(4001, "session not found")
            delegate.show()
            advanceUntilIdle()
            assertEquals(
                UiText.res(R.string.checkpoints_err_session_gone),
                (delegate.uiState.value.phase as CheckpointsPhase.Error).message,
            )
        }

    @Test
    fun `a list answer that arrives after the sheet was closed is dropped`() =
        testScope.runTest {
            val gate = CompletableDeferred<CheckpointResult<RollbackListResult>>()
            coEvery { repo.list(any()) } coAnswers { gate.await() }

            delegate.show()
            advanceUntilIdle()
            delegate.hide()
            gate.complete(CheckpointResult.Success(RollbackListResult(enabled = true, checkpoints = listOf(newest))))
            advanceUntilIdle()

            assertTrue(
                delegate.uiState.value.items
                    .isEmpty(),
            )
            assertFalse(delegate.uiState.value.isVisible)
        }

    // ── detail ──

    @Test
    fun `selecting a checkpoint loads and parses its changes`() =
        testScope.runTest {
            val item = openAndSelectOldest()

            val state = delegate.uiState.value
            assertEquals(item, state.selected)
            val loaded = state.detail as CheckpointDetailPhase.Loaded
            assertEquals(listOf("created_later.txt", "src/app.py"), loaded.changes.files.map { it.path })
            coVerify { repo.diff("sess-1", item.hash) }
        }

    @Test
    fun `a diff failure stays inside the detail view`() =
        testScope.runTest {
            coEvery { repo.diff(any(), any()) } returns CheckpointResult.Failure(5022, "no luck")

            openAndSelectOldest()

            assertTrue(delegate.uiState.value.detail is CheckpointDetailPhase.Error)
            assertEquals(CheckpointsPhase.Loaded, delegate.uiState.value.phase)
        }

    @Test
    fun `back returns to the list`() =
        testScope.runTest {
            openAndSelectOldest()

            delegate.back()

            assertNull(delegate.uiState.value.selected)
            assertNull(delegate.uiState.value.detail)
        }

    // ── restore ──

    @Test
    fun `nothing is restored without a confirmation`() =
        testScope.runTest {
            openAndSelectOldest()

            delegate.confirmRestore()
            advanceUntilIdle()
            coVerify(exactly = 0) { repo.restore(any(), any(), any()) }

            delegate.requestRestore(null)
            assertEquals(
                null,
                delegate.uiState.value.pendingRestore
                    ?.filePath,
            )
            assertNotNull(delegate.uiState.value.pendingRestore)
            coVerify(exactly = 0) { repo.restore(any(), any(), any()) }

            delegate.cancelRestore()
            delegate.confirmRestore()
            advanceUntilIdle()
            assertNull(delegate.uiState.value.pendingRestore)
            coVerify(exactly = 0) { repo.restore(any(), any(), any()) }
        }

    @Test
    fun `a confirmed full restore rewinds the chat and refreshes list and diff`() =
        testScope.runTest {
            val item = openAndSelectOldest()

            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()

            coVerify(exactly = 1) { repo.restore("sess-1", item.hash, null) }
            val state = delegate.uiState.value
            assertTrue("the host must reload the history", state.historyRewound)
            assertEquals(2, state.historyRemoved)
            assertFalse(state.isRestoring)
            assertNull(state.pendingRestore)
            assertFalse(state.outcome!!.isError)
            assertEquals(
                UiText.plural(R.plurals.checkpoints_restored_all_rewound, 2, item.shortHash, 2),
                state.outcome!!.message,
            )
            coVerify(exactly = 2) { repo.list("sess-1") }
            coVerify(exactly = 2) { repo.diff("sess-1", item.hash) }
        }

    @Test
    fun `a full restore that removed nothing says so without a count`() =
        testScope.runTest {
            coEvery { repo.restore(any(), any(), any()) } returns
                CheckpointResult.Success(RollbackRestoreResult(success = true, restoredTo = "a65f458b"))
            val item = openAndSelectOldest()

            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()

            val message =
                delegate.uiState.value.outcome!!
                    .message
            assertEquals(UiText.res(R.string.checkpoints_restored_all, item.shortHash), message)
            assertTrue(delegate.uiState.value.historyRewound)
        }

    private fun outcomeOf(result: RollbackRestoreResult): CheckpointOutcome {
        coEvery { repo.restore(any(), any(), any()) } returns CheckpointResult.Success(result)
        testScope.runTest {
            openAndSelectOldest()
            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()
        }
        return delegate.uiState.value.outcome!!
    }

    @Test
    fun `a full restore names what the server kept and what it could not delete`() {
        val outcome =
            outcomeOf(
                RollbackRestoreResult(
                    success = true,
                    restoredFiles = listOf("app.py"),
                    skippedUserEdits = listOf("notes.md"),
                    skippedOversize = listOf("model.bin"),
                    failedDeletes = List(6) { "new$it.txt" },
                ),
            )

        assertFalse(outcome.isError)
        assertEquals(
            listOf(
                UiText.plural(R.plurals.checkpoints_kept_user_edits, 1, 1, "notes.md"),
                UiText.plural(R.plurals.checkpoints_kept_oversize, 1, 1, "model.bin"),
                UiText.plural(
                    R.plurals.checkpoints_failed_deletes,
                    6,
                    6,
                    "new0.txt, new1.txt, new2.txt, new3.txt, new4.txt, …",
                ),
            ),
            outcome.details,
        )
    }

    @Test
    fun `a full restore that kept every file does not claim that files were restored`() {
        val outcome =
            outcomeOf(
                RollbackRestoreResult(
                    success = true,
                    restoredFiles = emptyList(),
                    skippedUserEdits = listOf("app.py"),
                    skippedOversize = emptyList(),
                    historyRemoved = 0,
                ),
            )

        assertEquals(UiText.res(R.string.checkpoints_restored_nothing), outcome.message)
        assertEquals(1, outcome.details.size)
    }

    @Test
    fun `restoring one file sends its path and leaves the chat alone`() =
        testScope.runTest {
            coEvery { repo.restore(any(), any(), any()) } returns
                CheckpointResult.Success(CheckpointFixtures.decode<RollbackRestoreResult>("restore_file"))
            val item = openAndSelectOldest()

            delegate.requestRestore("src/app.py")
            assertEquals(
                "src/app.py",
                delegate.uiState.value.pendingRestore!!
                    .filePath,
            )
            delegate.confirmRestore()
            advanceUntilIdle()

            coVerify(exactly = 1) { repo.restore("sess-1", item.hash, "src/app.py") }
            assertFalse(delegate.uiState.value.historyRewound)
            assertEquals(
                UiText.res(R.string.checkpoints_restored_file, "src/app.py", item.shortHash),
                delegate.uiState.value.outcome!!
                    .message,
            )
        }

    @Test
    fun `a restore the gateway reports as failed shows its error and does not rewind`() =
        testScope.runTest {
            val refused = CheckpointFixtures.decode<RollbackRestoreResult>("restore_file_not_in_checkpoint")
            coEvery { repo.restore(any(), any(), any()) } returns CheckpointResult.Success(refused)
            openAndSelectOldest()

            delegate.requestRestore("created_later.txt")
            delegate.confirmRestore()
            advanceUntilIdle()

            val outcome = delegate.uiState.value.outcome!!
            assertTrue(outcome.isError)
            assertFalse(delegate.uiState.value.historyRewound)
        }

    @Test
    fun `a busy agent refuses a full restore and nothing is rewound`() =
        testScope.runTest {
            coEvery { repo.restore(any(), any(), any()) } returns CheckpointResult.Failure(4009, "busy")
            openAndSelectOldest()

            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()

            assertEquals(
                UiText.res(R.string.checkpoints_err_busy),
                delegate.uiState.value.outcome!!
                    .message,
            )
            assertFalse(delegate.uiState.value.historyRewound)
        }

    @Test
    fun `a full restore without an answer still reloads the history, a file restore does not`() =
        testScope.runTest {
            coEvery { repo.restore(any(), any(), any()) } returns CheckpointResult.Failure(0, "timeout")
            openAndSelectOldest()

            delegate.requestRestore("src/app.py")
            delegate.confirmRestore()
            advanceUntilIdle()
            assertFalse(delegate.uiState.value.historyRewound)

            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()
            assertTrue(delegate.uiState.value.historyRewound)
        }

    @Test
    fun `a second tap while a restore runs does not send a second restore`() =
        testScope.runTest {
            val gate = CompletableDeferred<CheckpointResult<RollbackRestoreResult>>()
            coEvery { repo.restore(any(), any(), any()) } coAnswers { gate.await() }
            openAndSelectOldest()

            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()
            assertTrue(delegate.uiState.value.isRestoring)
            delegate.requestRestore(null)
            delegate.confirmRestore()
            assertNull("no new confirmation while restoring", delegate.uiState.value.pendingRestore)
            gate.complete(CheckpointResult.Success(CheckpointFixtures.decode("restore_all")))
            advanceUntilIdle()

            coVerify(exactly = 1) { repo.restore(any(), any(), any()) }
        }

    @Test
    fun `closing the sheet during a restore keeps the result so the chat still reloads`() =
        testScope.runTest {
            val gate = CompletableDeferred<CheckpointResult<RollbackRestoreResult>>()
            coEvery { repo.restore(any(), any(), any()) } coAnswers { gate.await() }
            openAndSelectOldest()
            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()

            delegate.hide()
            gate.complete(CheckpointResult.Success(CheckpointFixtures.decode("restore_all")))
            advanceUntilIdle()

            assertTrue(delegate.uiState.value.historyRewound)
            assertFalse(delegate.uiState.value.isRestoring)
        }

    @Test
    fun `a restore that finishes after the active session changed does not reload the new chat`() =
        testScope.runTest {
            val gate = CompletableDeferred<CheckpointResult<RollbackRestoreResult>>()
            coEvery { repo.restore(any(), any(), any()) } coAnswers { gate.await() }
            openAndSelectOldest()
            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()

            sessionId = "sess-2"
            delegate.onActiveSessionChanged(serverChanged = false)
            gate.complete(CheckpointResult.Success(CheckpointFixtures.decode("restore_all")))
            advanceUntilIdle()

            assertFalse(delegate.uiState.value.historyRewound)
        }

    @Test
    fun `the host acknowledges the reload`() =
        testScope.runTest {
            openAndSelectOldest()
            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()

            delegate.historyReloadHandled()

            assertFalse(delegate.uiState.value.historyRewound)
            assertEquals(0, delegate.uiState.value.historyRemoved)
        }

    @Test
    fun `unsupported answer to a restore is reported and hides the entry`() =
        testScope.runTest {
            coEvery { repo.restore(any(), any(), any()) } returns CheckpointResult.Unsupported
            openAndSelectOldest()

            delegate.requestRestore(null)
            delegate.confirmRestore()
            advanceUntilIdle()

            assertTrue(delegate.uiState.value.unsupported)
            assertTrue(
                delegate.uiState.value.outcome!!
                    .isError,
            )
        }

    // ── helpers ──

    @Test
    fun `timestamps parse from git's strict ISO format and fail soft`() {
        assertEquals(1797825302000L, ChatCheckpointsDelegate.parseTimestamp("2026-12-21T04:55:02+01:00"))
        assertNull(ChatCheckpointsDelegate.parseTimestamp(""))
        assertNull(ChatCheckpointsDelegate.parseTimestamp("yesterday"))
    }
}
