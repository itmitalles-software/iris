package io.wutz.apollo.testutil

import io.mockk.every
import io.mockk.mockk
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.Description

class NoRealApiClientRuleTest {
    private val description = Description.createTestDescription(NoRealApiClientRuleTest::class.java, "guard")

    @Test
    fun `unstubbed hermesApi access throws AssertionError and fails teardown`() {
        val rule = NoRealApiClientRule()
        rule.install(description)

        val direct = assertThrows(AssertionError::class.java) { ApiClient.hermesApi }
        assertTrue(direct.message.orEmpty().contains("Unstubbed ApiClient.hermesApi access"))

        val teardown = assertThrows(AssertionError::class.java) { rule.uninstallAndVerify() }
        assertSame(direct, teardown)
    }

    @Test
    fun `swallowed access still fails teardown`() {
        val rule = NoRealApiClientRule()
        rule.install(description)

        runCatching { ApiClient.createTempService("http://127.0.0.1:9119/", "tok") }

        val teardown = assertThrows(AssertionError::class.java) { rule.uninstallAndVerify() }
        assertTrue(teardown.message.orEmpty().contains("Unstubbed ApiClient.createTempService access"))
    }

    @Test
    fun `delegated kanbanApi access fails through hermesApi guard`() {
        val rule = NoRealApiClientRule()
        rule.install(description)

        assertThrows(AssertionError::class.java) { ApiClient.kanbanApi }

        val teardown = assertThrows(AssertionError::class.java) { rule.uninstallAndVerify() }
        assertTrue(teardown.message.orEmpty().contains("Unstubbed ApiClient.hermesApi access"))
    }

    @Test
    fun `explicit stub overrides the guard cleanly`() {
        val rule = NoRealApiClientRule()
        rule.install(description)
        val stub = mockk<HermesApiService>(relaxed = true)
        every { ApiClient.hermesApi } returns stub

        assertSame(stub, ApiClient.hermesApi)
        assertSame(stub, ApiClient.kanbanApi)

        rule.uninstallAndVerify()
    }
}
