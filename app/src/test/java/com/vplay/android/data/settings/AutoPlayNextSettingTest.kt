/*
 * 创建时间：2026-09-10 14:00:00
 *
 * 自动连播偏好读取决策测试：区分"键不存在"与"用户显式关闭"，两者语义不同。
 */

package com.vplay.android.data.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPlayNextSettingTest {

    @Test
    fun default_isEnabledToPreservePreExistingBehavior() {
        // 接入设置项之前播放器就是无条件连播，默认值必须保持该行为
        assertTrue(DEFAULT_AUTO_PLAY_NEXT_ENABLED)
    }

    @Test
    fun resolveAutoPlayNextEnabled_missingKeyFallsBackToEnabled() {
        // 新装/清数据/读盘失败都表现为"没有值"，不能误判成"用户关过连播"
        assertTrue(resolveAutoPlayNextEnabled(null))
    }

    @Test
    fun resolveAutoPlayNextEnabled_respectsExplicitStoredValue() {
        assertTrue(resolveAutoPlayNextEnabled(true))
        assertFalse(resolveAutoPlayNextEnabled(false))
    }
}
