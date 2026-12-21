package io.wutz.apollo.testutil

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cancels every coroutine of this ViewModel's scope and waits (bounded) until each one has finished.
 *
 * A ViewModel built with its default `Dispatchers.IO` can still have work in flight when a test ends. That
 * work resumes on `Dispatchers.Main` after `Dispatchers.resetMain()`, which has no dispatcher then, and
 * `kotlinx-coroutines-test` reports the error at the next `runTest` of the same JVM (`UncaughtExceptionsBeforeTest`,
 * a failure in an unrelated class, #60). Call this first in `@After`, before `resetMain()` and `unmockkAll()`.
 *
 * Only for a Main dispatcher that resumes inline (for example `UnconfinedTestDispatcher`); with a
 * `StandardTestDispatcher` the continuation waits for the scheduler, so the wait runs into [timeoutMs].
 */
fun ViewModel.drainViewModelScope(timeoutMs: Long = 2_000L) {
    runBlocking {
        withTimeoutOrNull(timeoutMs) {
            viewModelScope.coroutineContext.job.children
                .toList()
                .forEach { it.cancelAndJoin() }
        }
    }
}
