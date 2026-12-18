package com.vplay.android.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 凭据脱敏回归：响应体摘要与「查看详细」都会离开进程（release logcat / 剪贴板），
 * 所以 header 形态、登录体密码、query token 三种真实写法都必须被抹掉。
 */
class SecretRedactionTest {

    @Test
    fun headerForm_tokenIsRedacted() {
        val redacted = redactSecrets("X-Emby-Token: abc123")
        assertFalse(redacted, redacted.contains("abc123"))
        assertTrue(redacted, redacted.contains("X-Emby-Token=***"))

        // 同一规则也要覆盖 bodySummary（进 release logcat 的那份）
        val summary = EmbyHttpException(
            "Users/u/Items",
            502,
            body = "GET /Users?api_key=abc123\nX-Emby-Token: abc123",
        ).bodySummary
        assertNotNull(summary)
        assertFalse(summary!!, summary.contains("abc123"))
    }

    @Test
    fun quotedTokenInAuthorizationHeader_isRedacted() {
        val redacted = redactSecrets(
            "X-Emby-Authorization: MediaBrowser Client=\"Vplay\", Device=\"Pixel\", Token=\"abc123\"",
        )
        assertFalse(redacted, redacted.contains("abc123"))
    }

    @Test
    fun loginBodyPassword_isRedacted() {
        for (body in listOf(
            "Pw=abc123&Username=user",
            """{"Username":"user","Pw":"abc123"}""",
            "password=abc123",
            "access_token=abc123",
        )) {
            val redacted = redactSecrets(body)
            assertFalse(redacted, redacted.contains("abc123"))
        }
    }

    @Test
    fun quotedJsonKeysAndAuthorizationSchemes_areRedacted() {
        // 真机取证里 404 详情曾漏出 {"token":"FAKE_TOKEN_123"}；带认证方案的 Authorization
        // 只在方案后面才是凭据，不一起吃掉就等于没脱敏
        for (text in listOf(
            """{"token":"FAKE_TOKEN_123"}""",
            """{"access_token": "abc123"}""",
            "Authorization: Bearer abc123",
            "authorization: basic abc123",
        )) {
            val redacted = redactSecrets(text)
            assertFalse(redacted, redacted.contains("abc123") || redacted.contains("FAKE_TOKEN_123"))
        }
    }

    @Test
    fun escapedQuotesInJsonValue_areFullyRedacted() {
        // 值里带转义引号时，`"[^"]*"` 会在第一个 `\"` 处停下，把后半截密码留在原文里
        val redacted = redactSecrets("""{"Pw":"abc\"def"}""")
        assertFalse(redacted, redacted.contains("abc"))
        assertFalse(redacted, redacted.contains("def"))
    }

    @Test
    fun commaOrSpaceInUnquotedValue_doesNotLeaveTail() {
        // 逗号与空格都是密码的合法字符；把它们当值边界等于把后半截密码留在原文里
        for (input in listOf("password=ab,cd", "Pw=ab cd", "access_token=ab;cd")) {
            val redacted = redactSecrets(input)
            assertFalse(input, redacted.contains("ab"))
            assertFalse(input, redacted.contains("cd"))
        }
    }

    @Test
    fun quotedSecretAcrossSummaryBoundary_isNotTruncatedIntoPlaintext() {
        // 开引号在 512 内、闭引号在 512 外：先截断再脱敏会让正则失配，明文前缀进 release 日志与详情弹窗
        val body = "Token=\"" + "SECRET" + "x".repeat(700) + "\""
        val summary = EmbyHttpException("Users/u/Items", 502, body = body).bodySummary

        assertNotNull(summary)
        assertFalse(summary!!, summary.contains("SECRET"))
        assertFalse(summary, summary.contains("xxx"))
        assertTrue(summary, summary.endsWith("..."))
        assertTrue(summary, summary.length <= 515)
    }

    @Test
    fun unterminatedQuotedValue_isStillRedacted() {
        // 代理/服务端把回显截断成 `Token="abc` 时，闭引号分支失配也必须整段打码
        val redacted = redactSecrets("X-Emby-Token: \"abc123")
        assertFalse(redacted, redacted.contains("abc123"))
    }

    @Test
    fun errorDetail_hasNoSecrets_andIsBounded() {
        val error = RuntimeException(
            "JSON input: {\"Pw\":\"abc123\"}\nX-Emby-Token: abc123\nToken=\"abc123\"",
            IllegalArgumentException("cause access_token=abc123"),
        )
        val detail = errorDetail(error)
        assertFalse(detail, detail.contains("abc123"))
        assertTrue(detail, detail.contains("***"))

        // 解码异常的 message 常内嵌整段响应体：详情弹窗必须有硬上限
        val huge = errorDetail(RuntimeException("x".repeat(10_000)))
        assertEquals(2_000, huge.length)
    }
}
