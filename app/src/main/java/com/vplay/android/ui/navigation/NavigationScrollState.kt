/*
 * 创建时间：2026-07-10 18:00:00
 *
 * 顶层页面返回时使用的滚动快照。只保存当前进程内的 UI 状态，不进入账号或内容缓存。
 */

package com.vplay.android.ui.navigation

data class ScrollPositionSnapshot(
    val index: Int,
    val offset: Int,
    // LargeTopAppBar 的折叠偏移：0f=完全展开，heightOffsetLimit=完全折叠；null=没有待恢复的偏移
    // 仅收藏页等带 LargeTopAppBar + 二级页跳转的页面使用；其他页面不受影响
    val heightOffset: Float? = null,
)

class NavigationScrollState {
    private val positions = mutableMapOf<String, ScrollPositionSnapshot>()

    fun snapshotFor(routeKey: String): ScrollPositionSnapshot? = positions[routeKey]

    /**
     * 清除指定键的快照。详情页新进入（非下钻返回）时调用：
     * 进程级旧快照只允许服务于"同一次下钻的返回"，不得用于外部新进入。
     */
    fun clear(routeKey: String) {
        positions.remove(routeKey)
    }

    fun save(routeKey: String, index: Int, offset: Int, heightOffset: Float? = null) {
        positions[routeKey] = ScrollPositionSnapshot(
            index = index.coerceAtLeast(0),
            offset = offset.coerceAtLeast(0),
            heightOffset = heightOffset,
        )
    }

    /**
     * 取出并清除保存的顶栏折叠偏移：恢复只允许消费一次。
     * 快照仅在跳二级页/详情时保存，tab 切换离开不会更新；若不清除，tab 切回时
     * rememberSaveable 已恢复的真实折叠状态会被这份过期值覆盖（列表在顶但顶栏折叠的错位）。
     */
    fun consumeHeightOffset(routeKey: String): Float? {
        val snapshot = positions[routeKey] ?: return null
        val heightOffset = snapshot.heightOffset ?: return null
        positions[routeKey] = snapshot.copy(heightOffset = null)
        return heightOffset
    }
}

/** 收藏下钻携带顶栏偏移，普通 tab 切换沿用当时的列表位置。 */
internal fun NavigationScrollState.pendingFavoritesPosition(): ScrollPositionSnapshot? =
    snapshotFor(FAVORITES_SCROLL_KEY)?.takeIf { it.heightOffset != null }

internal fun resolveInitialScrollPosition(
    savedPosition: ScrollPositionSnapshot?,
    itemCount: Int,
): ScrollPositionSnapshot {
    if (savedPosition == null || itemCount <= 0) {
        return ScrollPositionSnapshot(index = 0, offset = 0)
    }
    return ScrollPositionSnapshot(
        index = savedPosition.index.coerceIn(0, itemCount - 1),
        offset = savedPosition.offset.coerceAtLeast(0),
    )
}

internal const val HOME_SCROLL_KEY = "home"
internal const val FAVORITES_SCROLL_KEY = "favorites"

internal fun libraryScrollKey(viewId: String?): String =
    "library:${viewId ?: "root"}"

internal fun detailScrollKey(itemId: String): String =
    "detail:$itemId"
