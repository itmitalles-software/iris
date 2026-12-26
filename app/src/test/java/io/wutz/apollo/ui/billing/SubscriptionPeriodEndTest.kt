package io.wutz.apollo.ui.billing

import io.wutz.apollo.data.model.SubscriptionCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionPeriodEndTest {
    @Test
    fun `a scheduled cancellation shows when it takes effect`() {
        val cancelled = SubscriptionCurrent(cycle_ends_at = "2027-01-02T00:00:00Z", cancel_at_period_end = true)

        assertEquals("2027-01-02T00:00:00Z", cancelled.periodEnd())
        assertEquals("2027-01-01", cancelled.copy(cancellation_effective_at = "2027-01-01").periodEnd())
        assertEquals(
            "Jan 1, 2027",
            cancelled
                .copy(cancellation_effective_at = "2027-01-01", cancellation_effective_display = "Jan 1, 2027")
                .periodEnd(),
        )
    }

    @Test
    fun `a running plan shows its renewal date`() {
        assertEquals("2027-01-02", SubscriptionCurrent(cycle_ends_at = "2027-01-02").periodEnd())
        assertNull(SubscriptionCurrent().periodEnd())
    }
}
