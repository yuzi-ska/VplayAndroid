/*
 * 创建时间：2026-07-26 12:00:00
 *
 * runCatchingCancellable 的取消传播契约测试。
 */

package com.vplay.android.util

import com.vplay.android.core.util.runCatchingCancellable
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CancellationTest {

    @Test
    fun `success value is wrapped`() = runTest {
        assertEquals(Result.success(7), runCatchingCancellable { 7 })
    }

    @Test
    fun `business exception is wrapped as failure`() = runTest {
        val result = runCatchingCancellable { error("boom") }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `cancellation exception propagates instead of being wrapped`() = runTest {
        try {
            runCatchingCancellable { throw CancellationException("cancelled") }
            fail("CancellationException should propagate")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
    }
}
