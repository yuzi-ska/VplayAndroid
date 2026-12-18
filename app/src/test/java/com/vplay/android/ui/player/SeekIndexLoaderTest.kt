/*
 * 创建时间：2026-11-14 23:40:00
 *
 * 预览索引状态机：松手取消必须回滚成可重试（否则本次播放内再无缩略图）、
 * 超时/异常落 Failed（下一次手势可重试一次）、服务端无索引是终态、Ready 后不重复请求。
 */

package com.vplay.android.ui.player

import com.vplay.android.domain.model.SeekThumbnail
import com.vplay.android.domain.model.SeekThumbnails
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SeekIndexLoaderTest {

    private val index = SeekThumbnails("item", "src", listOf(SeekThumbnail(0L, "tag")))

    /** D1：Loading 期间被取消（松手）→ 回到可重试，下一次手势真的会再发请求。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelledWhileLoading_rollsBackSoNextGestureRetries() = runTest {
        var calls = 0
        val loader = SeekIndexLoader(load = {
            calls += 1
            if (calls == 1) awaitCancellation() else index
        })

        val job = launch { loader.attempt("item|src") }
        // 只跑到挂起点：advanceUntilIdle 会把 3 秒超时也推过去，测不到「取消」这条路径
        runCurrent()
        assertEquals(SeekIndexState.Loading, loader.state)

        job.cancelAndJoin()
        assertEquals(SeekIndexState.NotLoaded, loader.state)

        loader.attempt("item|src")
        assertEquals(2, calls)
        assertEquals(SeekIndexState.Ready(index), loader.state)
    }

    /** D2：超时是可重试的 Failed，不是终态 Unavailable。 */
    @Test
    fun timeout_landsInFailedAndRetriesOnNextGesture() = runTest {
        var calls = 0
        val loader = SeekIndexLoader(load = {
            calls += 1
            delay(10_000)
            index
        })

        loader.attempt("item|src")
        assertEquals(SeekIndexState.Failed, loader.state)

        loader.attempt("item|src")
        assertEquals(2, calls)
    }

    /** D2：网络/5xx/解析异常同样落 Failed，可以再试一次。 */
    @Test
    fun requestException_landsInFailedNotUnavailable() = runTest {
        var calls = 0
        val loader = SeekIndexLoader(load = {
            calls += 1
            if (calls == 1) throw IOException("socket reset") else index
        })

        loader.attempt("item|src")
        assertEquals(SeekIndexState.Failed, loader.state)

        loader.attempt("item|src")
        assertEquals(SeekIndexState.Ready(index), loader.state)
    }

    /** D2：服务端明确无索引（null）是终态，本次播放内不再请求。 */
    @Test
    fun explicitNoIndex_isTerminalAndNeverRetried() = runTest {
        var calls = 0
        val loader = SeekIndexLoader(load = {
            calls += 1
            null
        })

        loader.attempt("item|src")
        assertEquals(SeekIndexState.Unavailable, loader.state)

        loader.attempt("item|src")
        assertEquals(1, calls)
        assertEquals(SeekIndexState.Unavailable, loader.state)
    }

    /** Ready 后同一手势内不重复请求（只有 NotLoaded/Failed 允许发起）。 */
    @Test
    fun readyState_doesNotRequestAgain() = runTest {
        var calls = 0
        val loader = SeekIndexLoader(load = {
            calls += 1
            index
        })

        loader.attempt("item|src")
        assertEquals(SeekIndexState.Ready(index), loader.state)

        loader.attempt("item|src")
        assertEquals(1, calls)

        assertEquals(false, SeekIndexState.Ready(index).canAttempt)
        assertEquals(true, SeekIndexState.Failed.canAttempt)
        assertEquals(false, SeekIndexState.Unavailable.canAttempt)
        assertEquals(false, SeekIndexState.Loading.canAttempt)
    }
}
