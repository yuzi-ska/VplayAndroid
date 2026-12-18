/*
 * 创建时间：2026-07-23 12:00:00
 *
 * 收藏分类：电影 / 剧集 / 单集，用于收藏根页入口与二级列表过滤。
 */

package com.vplay.android.ui.favorites

import com.vplay.android.domain.model.BaseItem

enum class FavoritesCategory(
    val routeKey: String,
    val title: String,
) {
    Movie(routeKey = "movie", title = "电影"),
    Series(routeKey = "series", title = "剧集"),
    Episode(routeKey = "episode", title = "单集"),
    ;

    fun matches(item: BaseItem): Boolean {
        val type = item.type.orEmpty()
        return when (this) {
            Movie -> type.equals("Movie", ignoreCase = true)
            Series -> type.equals("Series", ignoreCase = true)
            Episode -> type.equals("Episode", ignoreCase = true)
        }
    }

    companion object {
        fun fromRouteKey(key: String?): FavoritesCategory? {
            if (key.isNullOrBlank()) return null
            return entries.firstOrNull { it.routeKey.equals(key, ignoreCase = true) }
        }
    }
}
