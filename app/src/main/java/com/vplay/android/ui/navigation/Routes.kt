/*
 * 创建时间：2026-06-24 12:00:00
 *
 * 导航路由常量：定义所有屏幕的路由路径。
 *
 * PLAYER 路由变更：
 * - 从 "player" 改为 "player/{itemId}"，支持传递媒体项 ID
 * - 新增 playerRoute(itemId) helper 用于构建路由字符串
 *
 * M2 临时测试：LibraryScreen 提供硬编码 itemId 入口，M5 DetailScreen 实装后移除。
 */

package com.vplay.android.ui.navigation

import com.vplay.android.core.util.UrlUtil

object Routes {
    const val LOGIN = "login"
    const val HOME = "home"
    // 底栏 tab 标识与路由 base：保持 "library"，底栏 navigate("library") 仍能命中带可选 viewId 的模板
    const val LIBRARY = "library"
    // composable 注册模板：支持从首页"查看全部"携带 viewId 直达指定媒体库内容
    const val LIBRARY_ROUTE = "library?viewId={viewId}"
    const val DETAIL = "detail/{itemId}"
    const val FAVORITES = "favorites"
    // 收藏二级页：movie / series / episode
    const val FAVORITES_CATEGORY = "favorites/{category}"
    const val PERSON = "person/{personId}"
    const val SETTINGS = "settings"
    const val SEARCH = "search"
    // resumeTicks 为可选 query：继续观看"继续播放"按钮携带 resume 位置，PlayerScreen seek 到该位置
    const val PLAYER = "player/{itemId}?resumeTicks={resumeTicks}"

    fun detailRoute(itemId: String): String {
        return "detail/${UrlUtil.encodeUriComponent(itemId)}"
    }

    fun personRoute(personId: String): String {
        return "person/${UrlUtil.encodeUriComponent(personId)}"
    }

    fun favoritesCategoryRoute(category: String): String {
        return "favorites/${UrlUtil.encodeUriComponent(category)}"
    }

    // viewId 为 null 时走底栏默认入口（媒体库网格）；非空时直达指定库内容
    fun libraryRoute(viewId: String? = null): String {
        return if (viewId == null) {
            LIBRARY
        } else {
            "library?viewId=${UrlUtil.encodeUriComponent(viewId)}"
        }
    }

    fun isLibraryRoute(route: String?): Boolean {
        return route?.startsWith(LIBRARY) == true
    }

    fun matchesBottomTabRoute(currentRoute: String?, targetRoute: String): Boolean {
        return if (targetRoute == LIBRARY) {
            isLibraryRoute(currentRoute)
        } else {
            currentRoute == targetRoute
        }
    }

    fun shouldNavigateBottomTab(
        currentRoute: String?,
        targetRoute: String,
    ): Boolean {
        return if (targetRoute == LIBRARY) {
            !isLibraryRoute(currentRoute)
        } else {
            currentRoute != targetRoute
        }
    }

    fun shouldRestoreBottomTabState(targetRoute: String): Boolean {
        return targetRoute != LIBRARY
    }

    fun playerRoute(itemId: String, resumeTicks: Long? = null): String {
        val encodedId = UrlUtil.encodeUriComponent(itemId)
        return if (resumeTicks != null && resumeTicks > 0) {
            "player/$encodedId?resumeTicks=$resumeTicks"
        } else {
            "player/$encodedId"
        }
    }
}

data class BottomTabRefreshRequest(
    val targetRoute: String,
    val token: Long,
)
