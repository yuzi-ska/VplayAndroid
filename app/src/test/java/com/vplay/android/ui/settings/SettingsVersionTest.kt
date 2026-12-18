/*
 * 设置页版本信息格式化测试。
 */

package com.vplay.android.ui.settings

import com.vplay.android.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsVersionTest {

    @Test
    fun formatAppVersionLabel_includesVersionNameAndCode() {
        val name = BuildConfig.VERSION_NAME.removeSuffix("-debug")
        val code = BuildConfig.VERSION_CODE
        assertEquals("v$name ($code)", formatAppVersionLabel(name, code))
    }

    @Test
    fun formatAppVersionLabel_keepsBuildVariantSuffix() {
        val name = BuildConfig.VERSION_NAME.removeSuffix("-debug") + "-debug"
        val code = BuildConfig.VERSION_CODE
        assertEquals("v$name ($code)", formatAppVersionLabel(name, code))
    }
}
