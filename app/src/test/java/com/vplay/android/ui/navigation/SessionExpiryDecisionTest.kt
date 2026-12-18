package com.vplay.android.ui.navigation

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 401 自动登出的判定单测：VplayApp 只应在失效 token 仍等于当前会话时清会话并登出一次。
 * 规则被抽出来后，启动预热的晚到事件、重复事件与重新登录后的旧 401 都能在 JVM 层回归。
 *
 * 这里用可变的当前 token 复刻真实实现的语义：`clearSession(expectedToken)` 只在 token 仍匹配时清。
 */
class SessionExpiryDecisionTest {

    @Test
    fun matchingToken_expiresSession() {
        assertTrue(shouldExpireSession("token-a", "token-a"))
    }

    @Test
    fun lateOld401AfterRelogin_isIgnored() {
        assertFalse(shouldExpireSession("token-b", "token-a"))
    }

    @Test
    fun noActiveSession_isIgnored() {
        assertFalse(shouldExpireSession(null, "token-a"))
    }

    @Test
    fun replayedExpiryOfSameSession_endsSessionExactlyOnce() = runTest {
        // replay=1 与并发的多个 401 会把同一事件重复投递：第二次到达时会话已被清空，
        // 必须被丢弃，不能二次 Toast、二次导航
        var sessionToken: String? = "token-a"
        var endSessionCount = 0
        suspend fun deliverExpiry() = handleAuthExpiry(
            expiredToken = "token-a",
            currentSessionToken = { sessionToken },
            clearSession = { expected -> clearIfToken(sessionToken, expected) { sessionToken = null } },
            endSession = { endSessionCount++ },
            clearReplayCache = {},
        )

        deliverExpiry()
        deliverExpiry()

        assertEquals(1, endSessionCount)
        assertNull(sessionToken)
    }

    @Test
    fun lateOld401AfterRelogin_keepsNewSessionAndDoesNotEndIt() = runTest {
        var sessionToken: String? = "token-a"
        var endSessionCount = 0
        suspend fun deliverExpiry(expiredToken: String) = handleAuthExpiry(
            expiredToken = expiredToken,
            currentSessionToken = { sessionToken },
            clearSession = { expected -> clearIfToken(sessionToken, expected) { sessionToken = null } },
            endSession = { endSessionCount++ },
            clearReplayCache = {},
        )

        deliverExpiry("token-a")
        sessionToken = "token-b" // 重新登录
        deliverExpiry("token-a") // 旧请求晚到的 401

        assertEquals(1, endSessionCount)
        assertEquals("token-b", sessionToken)
    }

    @Test
    fun clearSessionFailure_stillEndsSession() = runTest {
        var endSessionCount = 0
        handleAuthExpiry(
            expiredToken = "token-a",
            currentSessionToken = { "token-a" },
            clearSession = { throw IllegalStateException("datastore unavailable") },
            endSession = { endSessionCount++ },
            clearReplayCache = {},
        )
        // 清会话失败也必须登出：留在失效 token 上只会让后续每个请求继续 401
        assertEquals(1, endSessionCount)
    }

    @Test
    fun sessionSwitchedBeforeClear_keepsNewSession_andDoesNotEndIt() = runTest {
        // 比对通过后、落盘前用户切了号：此时条件清返回 false，新会话不能被清、也不能被踢回登录页
        var sessionToken: String? = "token-a"
        var endSessionCount = 0
        handleAuthExpiry(
            expiredToken = "token-a",
            currentSessionToken = { sessionToken }, // 读到的是旧 token
            clearSession = { expected ->
                sessionToken = "token-b" // 恰在此刻切换到新账号
                clearIfToken(sessionToken, expected) { sessionToken = null }
            },
            endSession = { endSessionCount++ },
            clearReplayCache = {},
        )

        assertEquals("token-b", sessionToken)
        assertEquals(0, endSessionCount)
    }

    @Test
    fun currentSessionTokenFailure_isSwallowed_soCollectorSurvives() = runTest {
        // DataStore 损坏时 loadSession 会抛：异常外泄会打断 VplayApp 的 collect，之后所有 401 都无人处理
        var endSessionCount = 0
        handleAuthExpiry(
            expiredToken = "token-a",
            currentSessionToken = { throw IllegalStateException("corrupted datastore") },
            clearSession = { true },
            endSession = { endSessionCount++ },
            clearReplayCache = {},
        )

        assertEquals(0, endSessionCount)
    }

    @Test
    fun endSessionFailure_isSwallowed() = runTest {
        handleAuthExpiry(
            expiredToken = "token-a",
            currentSessionToken = { "token-a" },
            clearSession = { true },
            endSession = { throw IllegalStateException("media service gone") },
            clearReplayCache = {},
        )
        // 走到这里就说明异常没外泄（外泄会让 runTest 失败）
    }

    @Test
    fun replayCacheIsCleared_evenWhenEventIsIrrelevant() = runTest {
        // 处理完（含直接丢弃的重复/旧事件）必须清重放缓存，否则 Activity 重建会再放一次旧 token
        var clearCount = 0
        handleAuthExpiry(
            expiredToken = "token-a",
            currentSessionToken = { "token-b" },
            clearSession = { true },
            endSession = {},
            clearReplayCache = { clearCount++ },
        )

        assertEquals(1, clearCount)
    }

    @Test
    fun replayCacheIsCleared_whenCurrentSessionTokenThrows() = runTest {
        var clearCount = 0
        handleAuthExpiry(
            expiredToken = "token-a",
            currentSessionToken = { throw IllegalStateException("corrupted datastore") },
            clearSession = { true },
            endSession = {},
            clearReplayCache = { clearCount++ },
        )

        assertEquals(1, clearCount)
    }

    /** 复刻 SessionDataStore.clearSession(expectedToken) 的条件写语义。 */
    private fun clearIfToken(
        currentToken: String?,
        expectedToken: String,
        clear: () -> Unit,
    ): Boolean {
        if (currentToken != expectedToken) return false
        clear()
        return true
    }
}
