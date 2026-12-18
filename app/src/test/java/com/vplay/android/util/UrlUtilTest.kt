/*
 * 创建时间：2026-06-27 16:30:00
 *
 * UrlUtil 测试：验证 URL 路径段编码在接口路径和导航路由中的可用性。
 */

package com.vplay.android.util

import com.vplay.android.core.util.UrlUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlUtilTest {

    @Test
    fun `encodeUriComponent - encodes reserved characters for path segment`() {
        val encoded = UrlUtil.encodeUriComponent("id/with ?% space")

        assertEquals("id%2Fwith%20%3F%25%20space", encoded)
        assertTrue(encoded.contains("%2F"))
        assertTrue(encoded.contains("%20"))
        assertTrue(encoded.contains("%3F"))
        assertTrue(encoded.contains("%25"))
        assertFalse(encoded.contains("/"))
        assertFalse(encoded.contains(" "))
        assertFalse(encoded.contains("?"))
    }
}
