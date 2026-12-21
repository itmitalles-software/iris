package io.wutz.apollo.testutil

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Installs [dispatcher] as `Dispatchers.Main` for each test and resets it afterwards, so a test class no longer
 * pairs `Dispatchers.setMain` in `@Before` with `resetMain` in `@After` by hand.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = StandardTestDispatcher(),
    private val guardApiClient: Boolean = true,
) : TestWatcher() {
    private val apiClientGuard = NoRealApiClientRule()

    override fun starting(description: Description) {
        if (guardApiClient) {
            apiClientGuard.install(description)
        }
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        try {
            Dispatchers.resetMain()
        } finally {
            if (guardApiClient) {
                apiClientGuard.uninstallAndVerify()
            }
        }
    }
}
