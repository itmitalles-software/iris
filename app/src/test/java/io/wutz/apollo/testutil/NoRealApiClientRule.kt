package io.wutz.apollo.testutil

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.wutz.apollo.data.remote.ApiClient
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.util.concurrent.atomic.AtomicReference

/**
 * Fails the causing unit test if it reaches the real [ApiClient] without stubbing it first.
 *
 * Only the three root service-building entry points (`hermesApi`, `createTempService`, `longRunningRetrofit`) are
 * stubbed. `kanbanApi` delegates to `hermesApi`, and `transcriptionService` / `longRunningKanbanService` delegate to
 * `longRunningRetrofit`, so leaving them unstubbed catches every network entry point without breaking tests that
 * stub only `ApiClient.hermesApi`. `ApiClient.rebuild()` performs no I/O and stays callable.
 *
 * Swallowed `Throwable`s (for example inside `runCatching` or `catch (t: Throwable)` in the system under test) are
 * recorded and rethrown during teardown so the leak still fails the test that triggered it.
 *
 * Installed automatically by [MainDispatcherRule] unless `guardApiClient = false`.
 */
class NoRealApiClientRule : TestWatcher() {
    private val recordedFailure = AtomicReference<AssertionError?>(null)

    override fun starting(description: Description) {
        install(description)
    }

    override fun finished(description: Description) {
        uninstallAndVerify()
    }

    internal fun install(description: Description) {
        recordedFailure.set(null)
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } answers { fail("hermesApi", description) }
        every { ApiClient.createTempService(any(), any()) } answers { fail("createTempService", description) }
        every { ApiClient.longRunningRetrofit(any()) } answers { fail("longRunningRetrofit", description) }
    }

    internal fun uninstallAndVerify() {
        unmockkObject(ApiClient)
        recordedFailure.getAndSet(null)?.let { throw it }
    }

    private fun fail(
        member: String,
        description: Description,
    ): Nothing {
        val error =
            AssertionError(
                "Unstubbed ApiClient.$member access in ${description.displayName}. " +
                    "Stub ApiClient in setUp (see docs/ARCHITECTURE.md, " +
                    "\"Keep ViewModel tests off the real network client\").",
            )
        recordedFailure.compareAndSet(null, error)
        throw error
    }
}
