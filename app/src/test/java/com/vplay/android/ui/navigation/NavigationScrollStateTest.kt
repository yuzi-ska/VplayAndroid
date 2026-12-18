package com.vplay.android.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationScrollStateTest {

    @Test
    fun resolveInitialScrollPosition_clampsToAvailableItems() {
        assertEquals(
            ScrollPositionSnapshot(index = 2, offset = 48),
            resolveInitialScrollPosition(
                savedPosition = ScrollPositionSnapshot(index = 8, offset = 48),
                itemCount = 3,
            ),
        )
    }

    @Test
    fun resolveInitialScrollPosition_withoutSavedPositionStartsAtZero() {
        assertEquals(
            ScrollPositionSnapshot(index = 0, offset = 0),
            resolveInitialScrollPosition(savedPosition = null, itemCount = 12),
        )
    }

    @Test
    fun navigationScrollState_savesNonNegativePosition() {
        val state = NavigationScrollState()

        state.save(routeKey = HOME_SCROLL_KEY, index = -2, offset = -1)

        assertEquals(
            ScrollPositionSnapshot(index = 0, offset = 0),
            state.snapshotFor(HOME_SCROLL_KEY),
        )
    }

    @Test
    fun consumeHeightOffset_returnsSavedValueOnceThenNull() {
        val state = NavigationScrollState()
        state.save(routeKey = FAVORITES_SCROLL_KEY, index = 3, offset = 10, heightOffset = -42f)

        assertEquals(ScrollPositionSnapshot(3, 10, -42f), state.pendingFavoritesPosition())
        assertEquals(-42f as Float?, state.consumeHeightOffset(FAVORITES_SCROLL_KEY))
        assertEquals(null, state.pendingFavoritesPosition())
        // 消费后清除：tab 切回时不得再用过期值覆盖 rememberSaveable 恢复的真实状态
        assertEquals(null, state.consumeHeightOffset(FAVORITES_SCROLL_KEY))
        // 列表位置快照不受影响
        assertEquals(3, state.snapshotFor(FAVORITES_SCROLL_KEY)?.index)
        assertEquals(10, state.snapshotFor(FAVORITES_SCROLL_KEY)?.offset)
    }

    @Test
    fun clear_removesSnapshotOnlyForGivenKey() {
        val state = NavigationScrollState()
        state.save(routeKey = "detail:a", index = 7, offset = 20)
        state.save(routeKey = "detail:b", index = 2, offset = 0)

        state.clear("detail:a")

        // 新进入详情页时清掉旧会话遗留快照 → 读取为 null（回退顶部）
        assertEquals(null, state.snapshotFor("detail:a"))
        // 其他 key 不受影响
        assertEquals(2, state.snapshotFor("detail:b")?.index)
    }
}
