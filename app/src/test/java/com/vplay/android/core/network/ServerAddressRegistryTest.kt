/*
 * 创建时间：2026-07-26 23:00:00
 *
 * 内网直连地址注册表测试：映射命中/未命中回退、URL 重写与清理语义。
 */

package com.vplay.android.core.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ServerAddressRegistryTest {

    @Before
    fun setUp() {
        ServerAddressRegistry.clear()
    }

    @After
    fun tearDown() {
        ServerAddressRegistry.clear()
    }

    @Test
    fun effectiveBaseUrl_withoutMapping_returnsNormalizedConfigured() {
        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl("https://public.example.com/"),
        )
    }

    @Test
    fun effectiveBaseUrl_withMapping_returnsEffective() {
        ServerAddressRegistry.update("https://public.example.com/", "http://192.168.1.10:8096/")

        assertEquals(
            "http://192.168.1.10:8096",
            ServerAddressRegistry.effectiveBaseUrl("https://public.example.com"),
        )
    }

    @Test
    fun remove_revertsToConfigured() {
        ServerAddressRegistry.update("https://public.example.com", "http://192.168.1.10:8096")
        ServerAddressRegistry.remove("https://public.example.com")

        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl("https://public.example.com"),
        )
    }

    @Test
    fun rebaseUrl_rewritesConfiguredPrefixOnly() {
        ServerAddressRegistry.update("https://public.example.com", "http://192.168.1.10:8096")

        // 配置地址前缀被替换为生效地址，路径与 query 保留
        assertEquals(
            "http://192.168.1.10:8096/Items/1/Images/Primary?tag=abc",
            ServerAddressRegistry.rebaseUrl(
                "https://public.example.com/Items/1/Images/Primary?tag=abc",
                "https://public.example.com",
            ),
        )
        // 非配置地址开头的 URL（外域）原样返回
        assertEquals(
            "https://other.example.com/Items/1",
            ServerAddressRegistry.rebaseUrl("https://other.example.com/Items/1", "https://public.example.com"),
        )
    }

    @Test
    fun rebaseUrl_withoutMapping_returnsInput() {
        assertEquals(
            "https://public.example.com/Items/1",
            ServerAddressRegistry.rebaseUrl("https://public.example.com/Items/1", "https://public.example.com"),
        )
    }

    @Test
    fun staleRefreshToken_cannotInstallMappingAfterClear() {
        val token = ServerAddressRegistry.beginRefresh("https://public.example.com")

        ServerAddressRegistry.clear()

        assertFalse(
            ServerAddressRegistry.updateIfCurrent(
                token = token,
                configuredServerUrl = "https://public.example.com",
                effectiveServerUrl = "http://192.168.1.10:8096",
            ),
        )
        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl("https://public.example.com"),
        )
    }

    @Test
    fun mappingVersion_changesWhenMappingChanges() {
        val initial = ServerAddressRegistry.mappingVersion.value

        ServerAddressRegistry.update("https://public.example.com", "http://192.168.1.10:8096")
        assertTrue(ServerAddressRegistry.mappingVersion.value > initial)

        val afterUpdate = ServerAddressRegistry.mappingVersion.value
        ServerAddressRegistry.remove("https://public.example.com")
        assertTrue(ServerAddressRegistry.mappingVersion.value > afterUpdate)
    }
}
