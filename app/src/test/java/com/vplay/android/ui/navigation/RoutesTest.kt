/*
 * 创建时间：2026-06-27 16:30:00
 *
 * Routes 测试：验证业务 ID 进入导航路径前会按单一路径段编码。
 */

package com.vplay.android.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutesTest {

    @Test
    fun `detailRoute - encodes reserved characters in item id`() {
        val route = Routes.detailRoute("id/with ?% space")

        assertTrue(route.startsWith("detail/"))
        assertEquals(1, route.count { it == '/' })
        assertTrue(route.contains("id%2Fwith%20%3F%25%20space"))
        assertFalse(route.contains(" "))
        assertFalse(route.contains("?"))
    }

    @Test
    fun `personRoute - encodes reserved characters in person id`() {
        val route = Routes.personRoute("person/with ?% space")

        assertTrue(route.startsWith("person/"))
        assertEquals(1, route.count { it == '/' })
        assertTrue(route.contains("person%2Fwith%20%3F%25%20space"))
        assertFalse(route.contains(" "))
        assertFalse(route.contains("?"))
    }

    @Test
    fun `playerRoute - encodes reserved characters in item id`() {
        val route = Routes.playerRoute("item/with ?% space")

        assertTrue(route.startsWith("player/"))
        assertEquals(1, route.count { it == '/' })
        assertTrue(route.contains("item%2Fwith%20%3F%25%20space"))
        assertFalse(route.contains(" "))
        assertFalse(route.contains("?"))
    }

    @Test
    fun `shouldNavigateBottomTab - ignores already selected non-library tab`() {
        assertFalse(
            Routes.shouldNavigateBottomTab(
                currentRoute = Routes.HOME,
                targetRoute = Routes.HOME,
            ),
        )
    }

    @Test
    fun `shouldNavigateBottomTab - library root click is no-op`() {
        assertFalse(
            Routes.shouldNavigateBottomTab(
                currentRoute = Routes.LIBRARY_ROUTE,
                targetRoute = Routes.LIBRARY,
            ),
        )
    }

    @Test
    fun `shouldNavigateBottomTab - library click while already in library is no-op`() {
        assertFalse(
            Routes.shouldNavigateBottomTab(
                currentRoute = Routes.LIBRARY,
                targetRoute = Routes.LIBRARY,
            ),
        )
    }

    @Test
    fun `isLibraryRoute - matches root and query variants`() {
        assertTrue(Routes.isLibraryRoute(Routes.LIBRARY))
        assertTrue(Routes.isLibraryRoute(Routes.LIBRARY_ROUTE))
        assertFalse(Routes.isLibraryRoute(Routes.HOME))
    }

    @Test
    fun `matchesBottomTabRoute - accepts library query variants`() {
        assertTrue(Routes.matchesBottomTabRoute(Routes.LIBRARY_ROUTE, Routes.LIBRARY))
        assertTrue(Routes.matchesBottomTabRoute(Routes.LIBRARY, Routes.LIBRARY))
        assertFalse(Routes.matchesBottomTabRoute(Routes.HOME, Routes.LIBRARY))
        assertTrue(Routes.matchesBottomTabRoute(Routes.HOME, Routes.HOME))
    }

    @Test
    fun `shouldRestoreBottomTabState - library does not restore old view id`() {
        assertFalse(Routes.shouldRestoreBottomTabState(Routes.LIBRARY))
        assertTrue(Routes.shouldRestoreBottomTabState(Routes.HOME))
    }
}
