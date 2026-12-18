package com.vplay.android.data.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 条件清会话判定：401 失效处理的「比对 → 落盘」之间用户可能已切号，
 * 只有落盘时的 access_token 仍等于失效 token 才能清。
 * （真实 SessionDataStore 走 Preferences DataStore 落盘，Windows 上 DataStore 二次写 rename 失败，
 * 所以这里覆盖判定本身；取值发生在同一次 edit 内由 clearSession 实现保证。）
 */
class SessionClearDecisionTest {

    @Test
    fun matchingToken_clearsSession() {
        assertTrue(shouldClearSession("token-a", "token-a"))
    }

    @Test
    fun tokenSwitchedBeforeClear_keepsNewSession() {
        assertFalse(shouldClearSession("token-a", "token-b"))
        assertFalse(shouldClearSession("token-a", null))
    }

    @Test
    fun noExpectedToken_clearsUnconditionally() {
        // 登出/删当前号不带 expectedToken：行为与修复前一致
        assertTrue(shouldClearSession(null, "token-b"))
        assertTrue(shouldClearSession(null, null))
    }
}
