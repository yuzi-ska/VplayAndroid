package com.vplay.android.core.log

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 日志出口脱敏回归：异常 message 常内嵌响应体（kotlinx 解码异常带 "JSON input"），
 * 而 release 下 w/e 会全量进 logcat。栈骨架必须留着，凭据值必须打码。
 */
class LoggerRedactionTest {

    @Test
    fun jsonAndHeaderSecretsInMessage_areRedacted_butStackStaysReadable() {
        val error = SerializationException(
            """JSON input: {"api_key":"abc123"} X-Emby-Token: abc123""",
        )
        val output = formatLogMessage("Load failed: itemId=item-1", error)

        assertFalse(output, output.contains("abc123"))
        assertTrue(output, output.contains("***"))
        // 排障信息不能一起被抹掉：message、异常类名、方法/行号
        assertTrue(output, output.contains("Load failed: itemId=item-1"))
        assertTrue(output, output.contains("kotlinx.serialization.SerializationException"))
        assertTrue(output, output.contains("\n\tat "))
        assertTrue(output, output.contains(".kt:"))
    }

    @Test
    fun quotedJsonTokenKey_fromDeviceLeak_isRedacted() {
        // 真机 404 详情曾实测漏出 {"token":"FAKE_TOKEN_123"} 形态
        val output = formatLogMessage("detail", RuntimeException("""{"token":"FAKE_TOKEN_123"}"""))

        assertFalse(output, output.contains("FAKE_TOKEN_123"))
        assertTrue(output, output.contains("***"))
    }

    @Test
    fun causeChain_isKept_andRedacted() {
        val error = RuntimeException(
            """{"api_key":"abc123"}""",
            IllegalArgumentException("cause access_token=abc123"),
        )
        val output = formatLogMessage("boom", error)

        assertFalse(output, output.contains("abc123"))
        assertTrue(output, output.contains("java.lang.RuntimeException"))
        assertTrue(output, output.contains("Caused by: "))
        assertTrue(output, output.contains("java.lang.IllegalArgumentException"))
    }

    @Test
    fun messageWithoutThrowable_isRedacted() {
        val output = formatLogMessage("request failed: X-Emby-Token: abc123", null)

        assertFalse(output, output.contains("abc123"))
        assertTrue(output, output.contains("X-Emby-Token=***"))
    }
}
