/*
 * 创建时间：2026-07-26 20:00:00
 *
 * 精选来源多选的持久化编解码与旧单选键迁移决策测试。
 */

package com.vplay.android.data.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class FeaturedSourceViewIdsCodecTest {

    @Test
    fun encode_trimsBlanksAndDeduplicatesKeepingOrder() {
        assertEquals(
            "a,b",
            encodeSourceViewIds(listOf(" a ", "b", "a", "", "  ")),
        )
        assertEquals("", encodeSourceViewIds(emptyList()))
    }

    @Test
    fun decode_trimsBlanksAndDeduplicates() {
        assertEquals(listOf("a", "b"), decodeSourceViewIds(" a, ,b ,a"))
        assertEquals(emptyList<String>(), decodeSourceViewIds(""))
        assertEquals(emptyList<String>(), decodeSourceViewIds(" , ,"))
    }

    @Test
    fun encodeDecode_roundTrips() {
        val ids = listOf("view-1", "view-2", "view-3")
        assertEquals(ids, decodeSourceViewIds(encodeSourceViewIds(ids)))
    }

    @Test
    fun defaults_areAllLibrariesForAllThreeSources() {
        // 空列表 = 全部库：默认值必须为空，否则接入筛选会静默改变既有用户的首页内容
        assertEquals(emptyList<String>(), DEFAULT_FEATURED_SOURCE_VIEW_IDS)
        assertEquals(emptyList<String>(), DEFAULT_CONTINUE_WATCHING_VIEW_IDS)
        assertEquals(emptyList<String>(), DEFAULT_LATEST_MEDIA_VIEW_IDS)
    }

    @Test
    fun resolve_multiKeyWins_evenWhenEmptyString() {
        // 多选键空串 = 用户显式选过"全部库"，绝不回退旧单选值
        assertEquals(
            emptyList<String>(),
            resolveFeaturedSourceViewIds(multiRaw = "", legacyRaw = "old-view"),
        )
        assertEquals(
            listOf("a", "b"),
            resolveFeaturedSourceViewIds(multiRaw = "a,b", legacyRaw = "old-view"),
        )
    }

    @Test
    fun resolve_missingMultiKeyMigratesLegacySingleValue() {
        assertEquals(
            listOf("old-view"),
            resolveFeaturedSourceViewIds(multiRaw = null, legacyRaw = " old-view "),
        )
    }

    @Test
    fun resolve_bothMissingFallsBackToAllLibraries() {
        assertEquals(
            DEFAULT_FEATURED_SOURCE_VIEW_IDS,
            resolveFeaturedSourceViewIds(multiRaw = null, legacyRaw = null),
        )
        assertEquals(
            DEFAULT_FEATURED_SOURCE_VIEW_IDS,
            resolveFeaturedSourceViewIds(multiRaw = null, legacyRaw = "  "),
        )
    }
}
