package io.wutz.apollo.testutil

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.runner.Description

/**
 * JUnit 5 counterpart to [MainDispatcherRule]: installs [dispatcher] as `Dispatchers.Main` before each test,
 * guards against unstubbed `ApiClient` access unless `guardApiClient = false`, and resets both afterwards.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherExtension(
    val dispatcher: TestDispatcher = StandardTestDispatcher(),
    private val guardApiClient: Boolean = true,
) : BeforeEachCallback,
    AfterEachCallback {
    private val apiClientGuard = NoRealApiClientRule()

    override fun beforeEach(context: ExtensionContext) {
        if (guardApiClient) {
            apiClientGuard.install(
                Description.createTestDescription(context.requiredTestClass, context.displayName),
            )
        }
        Dispatchers.setMain(dispatcher)
    }

    override fun afterEach(context: ExtensionContext) {
        try {
            Dispatchers.resetMain()
        } finally {
            if (guardApiClient) {
                apiClientGuard.uninstallAndVerify()
            }
        }
    }
}
