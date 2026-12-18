/*
 * 创建时间：2026-09-01 21:30:00
 *
 * 媒体库排序持久化 codec 的行为测试：
 * - 往返与空值边界（空 map / 空串 / 垃圾 JSON / 非嵌套结构都安全回退空 map）
 * - 容量裁剪：账号数与单账号库数各自超限时丢最旧条目
 */

package com.vplay.android.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySortModesCodecTest {

    @Test
    fun encodeDecodeRoundTrips() {
        val map = mapOf(
            "srv::user-1" to mapOf("view-1" to "YEAR", "view-2" to "RATING"),
            "srv::user-2" to mapOf("view-1" to "RECENT"),
        )

        assertEquals(map, decodeLibrarySortModes(encodeLibrarySortModes(map)))
    }

    @Test
    fun encodeEmptyMapAndDecodeBlankOrGarbageReturnEmpty() {
        assertEquals(emptyMap<String, Map<String, String>>(), decodeLibrarySortModes(encodeLibrarySortModes(emptyMap())))
        assertEquals(emptyMap<String, Map<String, String>>(), decodeLibrarySortModes(""))
        assertEquals(emptyMap<String, Map<String, String>>(), decodeLibrarySortModes("not json"))
        // 合法 JSON 但不是预期结构：回退空 map 而不是崩溃
        assertEquals(emptyMap<String, Map<String, String>>(), decodeLibrarySortModes("""["a","b"]"""))
    }

    @Test
    fun upsertPrunesOldestViewsBeyondCap() {
        var map = mapOf("srv::u" to emptyMap<String, String>())
        repeat(LIBRARY_SORT_MAX_VIEWS_PER_ACCOUNT + 1) { index ->
            map = upsertLibrarySortEntry(map, "srv::u", "view-$index", "YEAR")
        }

        val views = map.getValue("srv::u")
        assertEquals(LIBRARY_SORT_MAX_VIEWS_PER_ACCOUNT, views.size)
        assertTrue(!views.containsKey("view-0"))
        assertTrue(views.containsKey("view-${LIBRARY_SORT_MAX_VIEWS_PER_ACCOUNT}"))
    }

    @Test
    fun upsertPrunesOldestAccountsBeyondCap() {
        var map = emptyMap<String, Map<String, String>>()
        repeat(LIBRARY_SORT_MAX_ACCOUNTS + 1) { index ->
            map = upsertLibrarySortEntry(map, "srv::user-$index", "view-1", "YEAR")
        }

        assertEquals(LIBRARY_SORT_MAX_ACCOUNTS, map.size)
        assertTrue(!map.containsKey("srv::user-0"))
        assertTrue(map.containsKey("srv::user-${LIBRARY_SORT_MAX_ACCOUNTS}"))
    }

    @Test
    fun upsertOverwritesExistingEntryWithoutGrowing() {
        var map = upsertLibrarySortEntry(emptyMap(), "srv::u", "view-1", "YEAR")
        map = upsertLibrarySortEntry(map, "srv::u", "view-1", "RATING")

        assertEquals(mapOf("view-1" to "RATING"), map.getValue("srv::u"))
    }

    @Test
    fun upsertRewriteRefreshesLruPosition() {
        // 先写 view-0/view-1，再重写 view-0 刷新其位置，随后灌满触发淘汰：
        // 被刷新过的 view-0 必须存活，最久未写的 view-1 被逐出
        var map = upsertLibrarySortEntry(emptyMap(), "srv::u", "view-0", "YEAR")
        map = upsertLibrarySortEntry(map, "srv::u", "view-1", "YEAR")
        map = upsertLibrarySortEntry(map, "srv::u", "view-0", "RATING")
        repeat(LIBRARY_SORT_MAX_VIEWS_PER_ACCOUNT - 2) { index ->
            map = upsertLibrarySortEntry(map, "srv::u", "view-fill-$index", "YEAR")
        }
        map = upsertLibrarySortEntry(map, "srv::u", "view-new", "YEAR")

        val views = map.getValue("srv::u")
        assertEquals(LIBRARY_SORT_MAX_VIEWS_PER_ACCOUNT, views.size)
        assertTrue(views.containsKey("view-0"))
        assertTrue(!views.containsKey("view-1"))
    }
}
