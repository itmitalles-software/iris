package io.wutz.apollo.ui.system

import android.app.Application
import android.net.Uri
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.model.ActionResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException

/** The picked archive lives in the ViewModel, so Restore works again after a failure and after a rotation. */
class SystemViewModelRestoreTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private val mockApp = mockk<Application>(relaxed = true)
    private val mockApi = mockk<HermesApiService>(relaxed = true)
    private val uri = mockk<Uri>()

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockApi
        every { mockApp.contentResolver.openInputStream(uri) } answers { ByteArrayInputStream(byteArrayOf(1, 2)) }
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun createViewModel() =
        SystemViewModel(mockApp, ioDispatcher = testDispatcher).apply {
            setImportFile(ImportFile(uri, "backup.zip", "application/zip"))
        }

    private fun SystemViewModel.restore() {
        restoreImportFile()
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `failed upload keeps the file so that restore can be repeated`() {
        coEvery { mockApi.importUpload(any(), any()) } returns Response.error(400, "{}".toResponseBody(null))
        val viewModel = createViewModel()

        viewModel.restore()

        assertEquals("backup.zip", viewModel.uiState.value.importFileName)
        assertFalse(viewModel.uiState.value.isImporting)

        coEvery { mockApi.importUpload(any(), any()) } returns Response.success(ActionResponse(ok = true))
        viewModel.restore()

        coVerify(exactly = 2) { mockApi.importUpload(any(), any()) }
        assertNull(viewModel.uiState.value.importFile)
        assertEquals(UiText.res(R.string.system_msg_import_started), viewModel.uiState.value.toastMessage)
    }

    @Test
    fun `unreadable file is reported and nothing is uploaded`() {
        every { mockApp.contentResolver.openInputStream(uri) } throws FileNotFoundException("gone")
        val viewModel = createViewModel()

        viewModel.restore()

        assertEquals(UiText.res(R.string.file_read_failed_reason, "gone"), viewModel.uiState.value.toastMessage)
        assertFalse(viewModel.uiState.value.isImporting)
        coVerify(exactly = 0) { mockApi.importUpload(any(), any()) }
    }
}
