/*
 * 创建时间：2026-09-25 12:20:00
 *
 * 弹弹play 协议纯函数测试：签名、匹配请求体、弹幕条目解析、文件名提取、降采样、文本池。
 */

package com.vplay.android.data.danmaku

import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuMode
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DandanplayProtocolTest {

    @Test
    fun titleSeason_readsExplicitChineseAndEnglishMarkers() {
        assertEquals(2, dandanplayTitleSeason("荒野求生 第二季(2007)【纪录片】from source"))
        assertEquals(2, dandanplayTitleSeason("荒野求生 第2季"))
        assertEquals(2, dandanplayTitleSeason("Example Show Season 2"))
        assertEquals(2, dandanplayTitleSeason("Example Show s02"))
        assertEquals(10, dandanplayTitleSeason("节目 第十季"))
        assertEquals(12, dandanplayTitleSeason("节目 第十二季"))
        assertEquals(20, dandanplayTitleSeason("节目 第二十季"))
        assertEquals(99, dandanplayTitleSeason("节目 第九十九季"))
        assertEquals(0, dandanplayTitleSeason("节目 Season 0"))
        assertNull(dandanplayTitleSeason("1917(2019)"))
        assertNull(dandanplayTitleSeason("节目【来源 Season 2】"))
    }

    @Test
    fun signature_matchesIndependentlyComputedValue() {
        // 期望值由独立实现（python hashlib + base64）算出，避免与实现同源自证
        assertEquals(
            "ldJK7o1GwPG8gwwvZCJc8f8woif9BmrLsK9TtPSyg8c=",
            dandanplaySignature("test-app", 1_700_000_000L, "/api/v2/match", "test-secret"),
        )
        assertEquals(
            "YkHRqhUbuzktdBI0gaV9Us3xQ5YYqIIjqb0zWr1GPZc=",
            dandanplaySignature("id", 1L, "/api/v2/comment/123", "sec"),
        )
    }

    @Test
    fun matchBody_omitsMissingSizeAndDuration() {
        val body = dandanplayMatchBody("movie.mkv", fileSizeBytes = null, durationSeconds = null)

        assertEquals("movie.mkv", body["fileName"]?.jsonPrimitive?.content)
        assertEquals(DANMAKU_MATCH_MODE_FILE_NAME_ONLY, body["matchMode"]?.jsonPrimitive?.content)
        assertNull(body["fileSize"])
        assertNull(body["videoDuration"])
    }

    @Test
    fun matchBody_includesPositiveSizeAndDuration() {
        val body = dandanplayMatchBody("movie.mkv", fileSizeBytes = 1234L, durationSeconds = 1440L)

        assertEquals(1234L, body["fileSize"]?.jsonPrimitive?.content?.toLong())
        assertEquals(1440L, body["videoDuration"]?.jsonPrimitive?.content?.toLong())
    }

    @Test
    fun parseComment_mapsAllSupportedModesAndColor() {
        val scroll = parseDandanplayComment(comment("12.34,1,16777215,user"), shiftMillis = 0L)
        val bottom = parseDandanplayComment(comment("1,4,255,user"), shiftMillis = 0L)
        val top = parseDandanplayComment(comment("0,5,0,user"), shiftMillis = 0L)

        assertEquals(DanmakuMode.Scroll, scroll?.mode)
        assertEquals(12_340L, scroll?.timeMs)
        // 颜色 255 = R0 G0 B255（纯蓝），高位补不透明通道
        assertEquals(0xFF0000FF.toInt(), bottom?.colorArgb)
        assertEquals(DanmakuMode.Bottom, bottom?.mode)
        assertEquals(DanmakuMode.Top, top?.mode)
        assertEquals(0xFF000000.toInt(), top?.colorArgb)
    }

    @Test
    fun parseComment_appliesShiftAndClampsAtZero() {
        // 提前 1.5s：10s 的弹幕应落在 8.5s
        assertEquals(8_500L, parseDandanplayComment(comment("10.0,1,16777215,u"), -1_500L)?.timeMs)
        // 偏移把时间推到负数时夹到 0，而不是丢弃这条弹幕
        assertEquals(0L, parseDandanplayComment(comment("0.5,1,16777215,u"), -3_000L)?.timeMs)
    }

    @Test
    fun parseComment_dropsMalformedEntries() {
        assertNull(parseDandanplayComment(comment("12.34,1,16777215"), 0L))          // 段数不足
        assertNull(parseDandanplayComment(comment("abc,1,16777215,u"), 0L))         // 时间非法
        assertNull(parseDandanplayComment(comment("1,9,16777215,u"), 0L))           // 模式不支持
        assertNull(parseDandanplayComment(comment("1,1,oops,u"), 0L))               // 颜色非法
        assertNull(parseDandanplayComment(comment("1,1,16777215,u").copy(m = "   "), 0L)) // 空文本
    }

    @Test
    fun parseComment_truncatesOverlongText() {
        val long = "长".repeat(DANMAKU_TEXT_MAX_LENGTH + 50)
        val item = parseDandanplayComment(comment("1,1,16777215,u").copy(m = long), 0L)

        assertEquals(DANMAKU_TEXT_MAX_LENGTH, item?.text?.length)
    }

    @Test
    fun fileNameFromPath_handlesPosixWindowsAndBlank() {
        assertEquals("a.mkv", fileNameFromPath("/media/movies/a.mkv"))
        assertEquals("b.mkv", fileNameFromPath("D:\\example.invalid\\TV\\b.mkv"))
        assertNull(fileNameFromPath(null))
        assertNull(fileNameFromPath("   "))
    }

    @Test
    fun normalizeTitle_stripsSourceSuffixAndTrailingYear() {
        // 兼容服务返回的作品名带类型/来源后缀（实测值），归一化后要能还原成剧名
        assertEquals("棋魂", dandanplayNormalizeTitle("棋魂(2020)【国产剧】from iqiyi"))
        assertEquals("棋魂：盲女棋后", dandanplayNormalizeTitle("棋魂：盲女棋后(2026)【动漫】from 360"))
        assertEquals("棋魂", dandanplayNormalizeTitle("棋魂（2020）"))
        assertEquals("葬送的芙莉莲", dandanplayNormalizeTitle("葬送的芙莉莲"))
        assertEquals("", dandanplayNormalizeTitle(""))
    }

    @Test
    fun titleYear_extractsYearFromWorkTitle() {
        assertEquals(2020, dandanplayTitleYear("棋魂(2020)【国产剧】from iqiyi"))
        assertEquals(2006, dandanplayTitleYear("荒野求生 第一季(2006)"))
        assertEquals(2015, dandanplayTitleYear("泰迪熊2(2015)【外语电影】from tencent"))
        assertNull(dandanplayTitleYear("葬送的芙莉莲【动漫】from 360"))
    }

    @Test
    fun commentUrl_acceptsOnlySafeHttpLinks() {
        // 参考客户端同款校验：http(s)、有 host、无凭据、长度受限
        assertEquals("https://www.iqiyi.com/v_x.html", dandanplayCommentUrl("https://www.iqiyi.com/v_x.html"))
        assertEquals("http://v.youku.com/x", dandanplayCommentUrl(" http://v.youku.com/x "))
        assertNull(dandanplayCommentUrl(null))
        assertNull(dandanplayCommentUrl(""))
        assertNull(dandanplayCommentUrl("javascript:alert(1)"))
        assertNull(dandanplayCommentUrl("file:///etc/passwd"))
        assertNull(dandanplayCommentUrl("https://user:pass@example.com/x"))
        assertNull(dandanplayCommentUrl("https://" + "a".repeat(2048)))
    }

    @Test
    fun failureDetail_hidesUncontrolledMessages() {
        // 详情行会显示在屏幕上：HTTP 文案可控就透出，其余异常只给类名
        assertEquals(
            "弹幕服务返回 HTTP 503",
            danmakuFailureDetail(DanmakuHttpException(503, "弹幕服务返回 HTTP 503")),
        )
        val leaked = IllegalArgumentException("Expected URL scheme 'http' or 'https' but no scheme was found for https://host/token/api/v2/match")
        assertEquals("IllegalArgumentException", danmakuFailureDetail(leaked))
        assertFalse(danmakuFailureDetail(leaked).contains("token"))
    }

    @Test
    fun downsample_keepsAllBelowLimit() {
        val items = listOf(item(0), item(1), item(2))

        assertSame(items, downsampleDanmakuItems(items, limit = 3))
    }

    @Test
    fun downsample_isOrderedAndCoversWholeTimeline() {
        val items = List(1000) { item(it.toLong()) }

        val sampled = downsampleDanmakuItems(items, limit = 100)

        assertEquals(100, sampled.size)
        assertEquals(true, sampled.map { it.timeMs }.zipWithNext().all { (a, b) -> a < b })
        // 覆盖到全片而不是只保留前段
        assertEquals(0L, sampled.first().timeMs)
        assertTrue(sampled.last().timeMs > 900L)
    }

    @Test
    fun textPool_reusesShortDuplicatesAndSkipsLongText() {
        val pool = DanmakuTextPool()
        val short = "哈哈"
        val first = pool.intern(short)
        val second = pool.intern(String(short.toCharArray()))

        assertSame(first, second)

        val long = "长".repeat(DANMAKU_TEXT_POOL_MAX_LENGTH + 1)
        assertSame(long, pool.intern(long))

        // 容量到顶后不再新增条目，但已缓存文本仍复用
        repeat(DANMAKU_TEXT_POOL_CAPACITY + 100) { index -> pool.intern("k$index") }
        assertSame(first, pool.intern("哈哈"))
        assertFalse(pool.intern("brand-new-key").isEmpty())
    }

    private fun comment(p: String) = DandanplayComment(cid = 42L, p = p, m = "弹幕")

    private fun item(timeMs: Long) = DanmakuItem(
        id = timeMs.toString(),
        timeMs = timeMs,
        text = "t$timeMs",
        mode = DanmakuMode.Scroll,
        colorArgb = 0xFFFFFFFF.toInt(),
    )
}
