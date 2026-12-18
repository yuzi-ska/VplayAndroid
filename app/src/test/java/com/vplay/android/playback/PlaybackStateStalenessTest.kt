/*
 * 创建时间：2026-09-18 12:00:00
 *
 * PlaybackStateStaleness 测试：打标只让版本单调前进，且晚到的订阅者能重放到最新值。
 * 它是进程内单例，用例一律按差值断言，不锁绝对值。
 */

package com.vplay.android.playback

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackStateStalenessTest {

    @Test
    fun markStoppedReported_advancesVersionMonotonically() = runTest {
        val before = PlaybackStateStaleness.version.value

        PlaybackStateStaleness.markStoppedReported()
        PlaybackStateStaleness.markStoppedReported()

        assertEquals(before + 2L, PlaybackStateStaleness.version.value)
    }

    @Test
    fun lateSubscriber_replaysLatestVersionSoNothingIsMissed() = runTest {
        val before = PlaybackStateStaleness.version.value

        // 连播场景：首页还不在组合中，多次打标先累积
        PlaybackStateStaleness.markStoppedReported()
        PlaybackStateStaleness.markStoppedReported()
        PlaybackStateStaleness.markStoppedReported()

        // 返回首页后新订阅读到的是最新值，不是"已经取走的空标志"
        assertEquals(before + 3L, PlaybackStateStaleness.version.first())
    }
}
