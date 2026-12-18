package com.vplay.android.core.network

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class UserFacingErrorMessageTest {

    @Test
    fun httpClientErrors_keepOriginalStatusCode_andReadableReason() {
        assertEquals(
            "登录已失效，请重新登录（HTTP 401）",
            userFacingErrorMessage(EmbyHttpException("Users/u/Views", 401), "兜底"),
        )
        assertEquals(
            "服务器拒绝访问，请稍后重试（HTTP 403）",
            userFacingErrorMessage(EmbyHttpException("Users/u/Views", 403), "兜底"),
        )
        assertEquals(
            "内容不存在或已被删除（HTTP 404）",
            userFacingErrorMessage(EmbyHttpException("Users/u/Items/x", 404), "兜底"),
        )
        // 未单列的 4xx 也要带原始状态码，不能只剩兜底文案
        assertEquals(
            "兜底（HTTP 400）",
            userFacingErrorMessage(EmbyHttpException("Users/u/Views", 400), "兜底"),
        )
    }

    @Test
    fun httpServerError_keepsStatusCode_butNotRequestPath() {
        val message = userFacingErrorMessage(EmbyHttpException("Users/u/Views", 503), "兜底")
        assertEquals("服务器开小差了，请稍后重试（HTTP 503）", message)
        // 状态码是排障主信息；请求路径（含 userId）与异常 message 不上屏
        assertTrue(message.contains("HTTP 503"))
        assertFalse(message.contains("Users/"))
        assertNoOriginalText(message, "HTTP request failed: Users/u/Views (status 503)")
    }

    @Test
    fun loginUnauthorized_andNotFound_useContextSpecificReason_withStatusCode() {
        assertEquals(
            "用户名或密码错误，请重试（HTTP 401）",
            userFacingErrorMessage(
                EmbyHttpException("Users/AuthenticateByName", 401),
                fallback = "登录失败，请重试",
                unauthorizedMessage = "用户名或密码错误，请重试",
                notFoundMessage = "服务器地址可能无效，请检查地址",
            ),
        )
        assertEquals(
            "服务器地址可能无效，请检查地址（HTTP 404）",
            userFacingErrorMessage(
                EmbyHttpException("Users/AuthenticateByName", 404),
                fallback = "登录失败，请重试",
                notFoundMessage = "服务器地址可能无效，请检查地址",
            ),
        )
    }

    @Test
    fun networkFailures_mapToNetworkHints_withoutInventingHttpCode() {
        val timeout = userFacingErrorMessage(SocketTimeoutException(), "兜底")
        assertEquals("连接超时，请检查网络后重试", timeout)
        assertFalse(timeout.contains("HTTP"))
        assertEquals(
            "无法连接服务器，请检查网络或服务器地址",
            userFacingErrorMessage(UnknownHostException("host"), "兜底"),
        )
        assertEquals(
            "无法连接服务器，请检查网络或服务器地址",
            userFacingErrorMessage(ConnectException("refused"), "兜底"),
        )
        assertEquals(
            "安全连接失败，请检查服务器证书",
            userFacingErrorMessage(SSLHandshakeException("bad cert"), "兜底"),
        )
        val ioFailure = userFacingErrorMessage(IOException("unexpected end of stream"), "兜底")
        assertEquals("网络连接失败，请检查网络后重试", ioFailure)
        assertNoOriginalText(ioFailure, "unexpected end of stream")
    }

    @Test
    fun parseFailure_mapsToDataError() {
        assertEquals(
            "服务器返回数据异常，请稍后重试",
            userFacingErrorMessage(SerializationException("Unexpected JSON token"), "兜底"),
        )
    }

    @Test
    fun authoredBusinessMessages_areKept() {
        assertEquals(
            "未登录，请先登录",
            userFacingErrorMessage(IllegalStateException("未登录，请先登录"), "兜底"),
        )
    }

    @Test
    fun unknownEnglishMessage_isReplacedByChineseFallback() {
        // 框架/英文原文（OkHttp、协程、DataStore 的 message）不能上屏
        val runtimeFailure = userFacingErrorMessage(RuntimeException("Network error"), "兜底")
        assertEquals("兜底", runtimeFailure)
        assertNoOriginalText(runtimeFailure, "Network error")
        assertEquals("兜底", userFacingErrorMessage(IllegalStateException("cache clear failed"), "兜底"))
        assertEquals("兜底", userFacingErrorMessage(IllegalArgumentException("store corrupted"), "兜底"))
    }

    @Test
    fun authoredMessageOrFallback_keepsOnlyCodeAuthoredChinese() {
        assertEquals("未登录，请先登录", authoredMessageOrFallback("未登录，请先登录", "兜底"))
        val englishFailure = authoredMessageOrFallback("cache clear failed", "兜底")
        assertEquals("兜底", englishFailure)
        assertNoOriginalText(englishFailure, "cache clear failed")
        assertEquals("兜底", authoredMessageOrFallback(null, "兜底"))
    }

    @Test
    fun unknownWithoutMessage_usesFallback() {
        assertEquals("兜底", userFacingErrorMessage(RuntimeException(), "兜底"))
    }

    @Test
    fun errorDetail_carriesRawText_thatMainMessageNeverShows() {
        val httpFailure = EmbyHttpException("Users/u/Views", 503, body = "Server Error")
        val httpDetail = errorDetail(httpFailure)
        assertTrue(httpDetail.contains("503"))
        assertTrue(httpDetail.contains("Users/u/Views"))
        assertTrue(httpDetail.contains("Server Error"))
        // 类型名是给用户看的诊断信息：不能是 R8 后的 "c"/"f9.c"。
        // 这里锁住「已知类型给稳定名字」的契约；release 里的真名由 proguard-rules.pro
        // 的 -keepnames class * extends java.lang.Throwable 兜底（JVM 单测本身不混淆）
        assertTrue(httpDetail, httpDetail.contains("EmbyHttpException"))
        // 反方向：主文案里不许出现原文
        val httpMessage = userFacingErrorMessage(httpFailure, "兜底")
        assertFalse(httpMessage.contains("Users/"))
        assertFalse(httpMessage.contains("HTTP request failed"))

        val plainFailure = RuntimeException("Network error", IllegalArgumentException("DNS down"))
        val plainDetail = errorDetail(plainFailure)
        assertTrue(plainDetail.contains("Network error"))
        // 直接原因也要带上，排障不用再猜
        assertTrue(plainDetail.contains("DNS down"))
        assertFalse(userFacingErrorMessage(plainFailure, "兜底").contains("Network error"))
    }

    /** 面向用户的文案里不允许出现异常 message 原文或任何「原始错误」拼接 */
    private fun assertNoOriginalText(message: String, rawMessage: String) {
        assertFalse(message.contains("原始错误"))
        assertFalse(message.contains(rawMessage))
    }
}
