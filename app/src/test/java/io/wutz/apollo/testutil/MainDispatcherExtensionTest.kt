package io.wutz.apollo.testutil

import io.mockk.every
import io.mockk.mockk
import io.wutz.apollo.data.remote.ApiClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtensionContext

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherExtensionTest {
    private fun fakeContext(): ExtensionContext {
        val ctx = mockk<ExtensionContext>(relaxed = true)
        every { ctx.requiredTestClass } returns MainDispatcherExtensionTest::class.java
        every { ctx.displayName } returns "sampleTest"
        return ctx
    }

    @Test
    fun guardsRealApiClientByDefaultAndReportsSwallowedAccess() {
        val extension = MainDispatcherExtension()
        val ctx = fakeContext()
        extension.beforeEach(ctx)
        val caught = runCatching { ApiClient.hermesApi }.exceptionOrNull()
        assertTrue(caught is AssertionError)
        assertTrue(caught?.message?.contains("Unstubbed ApiClient.hermesApi") == true)

        val teardownError = assertThrows(AssertionError::class.java) { extension.afterEach(ctx) }
        assertTrue(teardownError.message?.contains("Unstubbed ApiClient.hermesApi") == true)
    }

    @Test
    fun allowStubbingInsideGuardedTest() {
        val extension = MainDispatcherExtension()
        val ctx = fakeContext()
        val fakeService = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
        extension.beforeEach(ctx)
        try {
            every { ApiClient.hermesApi } returns fakeService
            assertSame(fakeService, ApiClient.hermesApi)
        } finally {
            extension.afterEach(ctx)
        }
    }

    @Test
    fun guardCanBeDisabledExplicitly() {
        val extension = MainDispatcherExtension(guardApiClient = false)
        val ctx = fakeContext()
        extension.beforeEach(ctx)
        try {
            assertEquals(true, extension.dispatcher.scheduler.currentTime == 0L)
        } finally {
            extension.afterEach(ctx)
        }
    }
}
