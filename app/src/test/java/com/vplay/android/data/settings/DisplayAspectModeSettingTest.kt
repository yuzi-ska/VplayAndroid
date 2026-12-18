/*
 * 创建时间：2026-10-04 23:40:00
 *
 * 画面比例偏好解析测试：默认自适应必须覆盖缺失键与损坏/未知值。
 */

package com.vplay.android.data.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayAspectModeSettingTest {

    @Test
    fun default_isFitToPreservePreExistingBehaviour() {
        // 接入设置项之前播放器就是自适应（保持片源比例完整显示），默认值不能静默改变观感
        assertEquals(DisplayAspectMode.FIT, DEFAULT_DISPLAY_ASPECT_MODE)
        assertEquals(DEFAULT_DISPLAY_ASPECT_MODE, resolveDisplayAspectMode(null))
    }

    @Test
    fun resolve_roundTripsEveryMode() {
        DisplayAspectMode.entries.forEach { mode ->
            assertEquals(mode, resolveDisplayAspectMode(mode.name))
        }
    }

    @Test
    fun resolve_unknownValueFallsBackToFit() {
        // 旧版本遗留值/损坏 blob：一律回退自适应，不抛错也不静默选到别的模式
        assertEquals(DEFAULT_DISPLAY_ASPECT_MODE, resolveDisplayAspectMode("NOT_A_MODE"))
        assertEquals(DEFAULT_DISPLAY_ASPECT_MODE, resolveDisplayAspectMode(""))
        assertEquals(DEFAULT_DISPLAY_ASPECT_MODE, resolveDisplayAspectMode("fit"))
    }
}
