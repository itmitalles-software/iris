package io.wutz.apollo.notification

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingAnnouncementsTest {
    private val announcements = PendingAnnouncements()

    @Test
    fun `the service waits until every received reply is announced`() =
        runTest {
            announcements.begin()
            announcements.begin()
            var retired = false
            launch {
                announcements.awaitDone()
                retired = true
            }
            advanceUntilIdle()
            assertFalse(retired)

            assertFalse(announcements.end())
            advanceUntilIdle()
            assertFalse(retired)

            assertTrue(announcements.end())
            advanceUntilIdle()
            assertTrue(retired)
        }

    @Test
    fun `a reply counted just after the status change is still waited for`() =
        runTest {
            var retired = false
            launch {
                announcements.awaitDone()
                retired = true
            }
            advanceTimeBy(100)
            announcements.begin()
            advanceUntilIdle()
            assertFalse(retired)

            announcements.end()
            advanceUntilIdle()
            assertTrue(retired)
        }

    @Test
    fun `nothing pending does not hold the service`() =
        runTest {
            var retired = false
            launch {
                announcements.awaitDone()
                retired = true
            }
            advanceUntilIdle()
            assertTrue(retired)
        }
}
