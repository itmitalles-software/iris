package io.wutz.apollo.ui.keys

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.EnvVarRevealResponse
import io.wutz.apollo.data.model.EnvVarUpdate
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.mapHttpError
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.ui.common.toUiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

/** Editing a stored key must neither wipe it with an empty value nor lose the typed value when the save fails. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeysViewModelEditTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private val mockApi = mockk<HermesApiService>(relaxed = true)

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockApi
        mockkObject(AuthManager)
        every { AuthManager.currentDataScope() } returns null
        coEvery { mockApi.getEnvVars() } returns Response.success(emptyMap())
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun editing(): KeysViewModel =
        KeysViewModel().also {
            it.ioDispatcher = testDispatcher
            it.startEditingKey(KEY)
        }

    private fun settle() {
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `a blank value is never sent and leaves the editor open`() {
        val vm = editing()

        vm.updateKey(KEY, "  ")
        settle()

        coVerify(exactly = 0) { mockApi.updateEnvVar(any()) }
        assertEquals(setOf(KEY), vm.uiState.value.editingKeys)
        assertEquals(UiText.res(R.string.keys_msg_key_value_required), vm.uiState.value.toastMessage)
    }

    @Test
    fun `a failed save keeps the editor open`() {
        coEvery { mockApi.updateEnvVar(any()) } returns Response.error(403, "".toResponseBody())
        val vm = editing()

        vm.updateKey(KEY, "new-value")
        assertEquals(setOf(KEY), vm.uiState.value.savingKeys)
        settle()

        assertEquals(setOf(KEY), vm.uiState.value.editingKeys)
        assertEquals(emptySet<String>(), vm.uiState.value.savingKeys)
        assertFalse(vm.uiState.value.keysChanged)
        assertEquals(
            UiText.failure(R.string.keys_msg_update_failed, mapHttpError(403).toUiText()),
            vm.uiState.value.toastMessage,
        )
    }

    @Test
    fun `a successful save closes the editor`() {
        coEvery { mockApi.updateEnvVar(any()) } returns Response.success(Unit)
        val vm = editing()

        vm.updateKey(KEY, "new-value")
        settle()

        coVerify(exactly = 1) { mockApi.updateEnvVar(EnvVarUpdate(KEY, "new-value")) }
        assertEquals(emptySet<String>(), vm.uiState.value.editingKeys)
        assertEquals(emptySet<String>(), vm.uiState.value.savingKeys)
    }

    @Test
    fun `updating an already-revealed key refreshes its revealed value`() {
        coEvery { mockApi.revealEnvVar(any()) } returns Response.success(EnvVarRevealResponse(KEY, "old-value"))
        coEvery { mockApi.updateEnvVar(any()) } returns Response.success(Unit)
        val vm = editing()

        vm.revealKey(KEY)
        settle()
        assertEquals("old-value", vm.uiState.value.revealedValues[KEY])

        vm.updateKey(KEY, "new-value")
        settle()
        assertEquals("new-value", vm.uiState.value.revealedValues[KEY])
    }

    @Test
    fun `updating a hidden key does not reveal it`() {
        coEvery { mockApi.updateEnvVar(any()) } returns Response.success(Unit)
        val vm = editing()

        vm.updateKey(KEY, "new-value")
        settle()

        assertNull(vm.uiState.value.revealedValues[KEY])
    }

    @Test
    fun `overwriting an already-revealed key via addKey updates its revealed value`() {
        coEvery { mockApi.revealEnvVar(any()) } returns Response.success(EnvVarRevealResponse(KEY, "old-value"))
        coEvery { mockApi.updateEnvVar(any()) } returns Response.success(Unit)
        val vm = KeysViewModel().also { it.ioDispatcher = testDispatcher }

        vm.revealKey(KEY)
        settle()
        vm.setNewKeyName(KEY)
        vm.setNewKeyValue("added-value")
        vm.addKey()
        settle()

        assertEquals("added-value", vm.uiState.value.revealedValues[KEY])
    }

    @Test
    fun `deleting an already-revealed key removes its revealed value`() {
        coEvery { mockApi.revealEnvVar(any()) } returns Response.success(EnvVarRevealResponse(KEY, "old-value"))
        coEvery { mockApi.deleteEnvVar(any()) } returns Response.success(Unit)
        val vm = KeysViewModel().also { it.ioDispatcher = testDispatcher }

        vm.revealKey(KEY)
        settle()
        vm.requestDeleteKey(KEY)
        vm.confirmDeleteKey()
        settle()

        assertNull(vm.uiState.value.revealedValues[KEY])
    }

    @Test
    fun `stale in-flight reveal does not overwrite a newer updated value`() {
        val revealGate = CompletableDeferred<Response<EnvVarRevealResponse>>()
        coEvery { mockApi.revealEnvVar(any()) } coAnswers { revealGate.await() }
        coEvery { mockApi.updateEnvVar(any()) } returns Response.success(Unit)
        val vm = editing()

        vm.revealKey(KEY)
        testDispatcher.scheduler.runCurrent()

        vm.updateKey(KEY, "new-value")
        settle()
        assertNull(vm.uiState.value.revealedValues[KEY])

        revealGate.complete(Response.success(EnvVarRevealResponse(KEY, "old-value")))
        settle()
        assertNull(vm.uiState.value.revealedValues[KEY])
    }

    private companion object {
        const val KEY = "OPENAI_API_KEY"
    }
}
