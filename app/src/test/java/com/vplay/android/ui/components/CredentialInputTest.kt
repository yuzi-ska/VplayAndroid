package com.vplay.android.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 凭据输入键盘契约的回归闸门。
 *
 * 背景（Compose 1.11.3 字节码事实）：KeyboardType.Password 只把 inputType 设成 129，
 * autoCorrectEnabled 默认 true 时还会 |= 0x8000(AUTO_CORRECT)——所以只给 keyboardType
 * 等于「密码变体 + 自动纠错」，必须两个一起给。这里断言的就是这两项。
 */
class CredentialInputTest {

    @Test
    fun passwordField_declaresPasswordType_andDisablesAutoCorrect() {
        assertEquals(KeyboardType.Password, PasswordKeyboardOptions.keyboardType)
        assertEquals(false, PasswordKeyboardOptions.autoCorrectEnabled)
    }

    @Test
    fun usernameField_keepsDefaultKeyboardType_butDisablesAutoCorrect() {
        // 只关自动纠错，不改键盘类型：用户名可能是邮箱/中文，普通文本键盘最合适
        assertEquals(KeyboardOptions().keyboardType, UsernameKeyboardOptions.keyboardType)
        assertEquals(false, UsernameKeyboardOptions.autoCorrectEnabled)
    }

    @Test
    fun serverUrlField_keepsUriKeyboard_andDisablesAutoCorrect() {
        assertEquals(KeyboardType.Uri, ServerUrlKeyboardOptions.keyboardType)
        assertEquals(false, ServerUrlKeyboardOptions.autoCorrectEnabled)
    }

    @Test
    fun isPlainHttpServerUrl_detectsOnlyHttp_withTrimAndCaseInsensitive() {
        assertTrue(isPlainHttpServerUrl("http://emby.local:8096"))
        assertTrue(isPlainHttpServerUrl("  HTTP://emby.local  "))
        assertFalse(isPlainHttpServerUrl("https://emby.local"))
        assertFalse(isPlainHttpServerUrl("emby.local:8096"))
        assertFalse(isPlainHttpServerUrl(""))
    }

    @Test
    fun serverUrlDisplayLabel_keepsProtocol_andMarksPlainHttp() {
        assertEquals("https://emby.local", serverUrlDisplayLabel("https://emby.local/"))
        // 协议不能剥掉：http 是明文连接，剥了等于把风险藏起来
        assertEquals("http://emby.local（明文）", serverUrlDisplayLabel("http://emby.local/"))
    }
}
