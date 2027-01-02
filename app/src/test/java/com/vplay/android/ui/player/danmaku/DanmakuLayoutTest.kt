/*
 * 弹幕布局与时钟测试：轨道数量、滚动防重叠与防追及、固定弹幕独占、密度准入、
 * 活动区间查询，以及位置插值的暂停/seek/倍速语义。
 */

package com.vplay.android.ui.player.danmaku

import com.vplay.android.data.danmaku.DANMAKU_ITEM_LIMIT
import com.vplay.android.data.settings.danmakuMaxOnScreen
import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuLayoutTest {

    private val viewWidth = 1000f
    private val textSize = 40f
    private val NARROW = "窄"
    private val WIDE = "宽"

    @Test
    fun laneCount_usesDisplayAreaAndLineHeight() {
        val laneHeight = textSize * DANMAKU_LANE_HEIGHT_FACTOR
        assertEquals(16, danmakuLaneCount(areaHeightPx = 800f, laneHeightPx = laneHeight))
        // 极小窗口也至少 1 条轨道
        assertEquals(1, danmakuLaneCount(areaHeightPx = 10f, laneHeightPx = laneHeight))
    }

    @Test
    fun layout_placesSparseScrollItemsWithoutDropping() {
        val items = listOf(
            scroll(timeMs = 0, text = "第一条"),
            scroll(timeMs = 3_000, text = "第二条"),
            scroll(timeMs = 6_000, text = "第三条"),
        )

        val layout = layout(items, laneCount = 3)

        assertEquals(3, layout.items.size)
        // 时间相隔足够时优先回到第一条轨道
        assertEquals(listOf(0, 0, 0), layout.items.map { it.laneIndex })
    }

    @Test
    fun layout_dropsItemWhenAllLanesAreBusy() {
        // 3 条轨道，同一时刻涌入 6 条 → 只能放下 3 条
        val items = List(6) { index -> scroll(timeMs = 0, text = "同时$index") }

        val layout = layout(items, laneCount = 3)

        assertEquals(3, layout.items.size)
    }

    @Test
    fun layout_preventsCatchUpInSameLane() {
        // 第一条很长（速度慢），第二条很短（速度快）：不能复用同一条轨道追上
        val items = listOf(
            scroll(timeMs = 0, text = "长".repeat(60)),
            scroll(timeMs = 2_000, text = "短"),
        )

        val layout = layout(items, laneCount = 2)

        assertEquals(2, layout.items.size)
        assertFalse(layout.items[0].laneIndex == layout.items[1].laneIndex)
    }

    @Test
    fun layout_rejectsFasterItemThatWouldCatchUpBeforePreviousLeavesScreen() {
        // 回归：防追及判定要按"上一条右边缘离开屏幕"计时（用左边缘会少算一个文本宽度）。
        // 宽 60 的上一条在 t=0 出发、宽 88 的下一条在 t=640 出发：两者在 t≈7086ms 相遇，
        // 而上一条右边缘要到 t≈7360ms 才出屏 → 必须拒掉下一条，否则会压字。
        // 宽度用自定义测量（默认 20px/字符 太粗，构造不出该窗口）。
        val items = listOf(
            scroll(timeMs = 0, text = NARROW),
            scroll(timeMs = 640, text = WIDE),
        )

        val layout = layoutDanmaku(
            items = items,
            viewWidthPx = 1000f,
            laneCount = 1,
            textSizePx = textSize,
            speedPercent = 100,
            maxOnScreen = 80,
            textWidthOf = { text -> if (text == NARROW) 60f else 88f },
        )

        assertEquals(1, layout.items.size)
    }

    @Test
    fun layout_allowsSameLaneAfterPreviousFullyEntered() {
        val items = listOf(
            scroll(timeMs = 0, text = "短"),
            scroll(timeMs = 6_000, text = "短"),
        )

        val layout = layout(items, laneCount = 1)

        assertEquals(2, layout.items.size)
        assertEquals(0, layout.items[1].laneIndex)
    }

    @Test
    fun layout_fixedDanmakuOccupiesLaneForWholeLife() {
        val items = listOf(
            fixed(timeMs = 0, mode = DanmakuMode.Top, text = "顶部"),
            fixed(timeMs = 100, mode = DanmakuMode.Top, text = "紧随其后"),
        )

        val layout = layout(items, laneCount = 2)

        assertEquals(2, layout.items.size)
        // 同一条轨道不会在同一瞬间叠两条固定弹幕
        assertFalse(layout.items[0].laneIndex == layout.items[1].laneIndex)
    }

    @Test
    fun layout_scrollDoesNotOverlapLiveFixedDanmaku() {
        // 回归：固定弹幕存活期内，滚动弹幕不得被分配到同一轨道（曾因 speed==0 被当成空轨而重叠）
        val items = listOf(
            fixed(timeMs = 0, mode = DanmakuMode.Top, text = "顶部常驻"),
            scroll(timeMs = 1_000, text = "滚动"),
        )

        val layout = layout(items, laneCount = 2)

        assertEquals(2, layout.items.size)
        assertFalse(
            "固定与滚动不得同轨",
            layout.items[0].laneIndex == layout.items[1].laneIndex,
        )
    }

    @Test
    fun layout_scrollIsDroppedWhenOnlyLaneHoldsLiveFixedDanmaku() {
        val items = listOf(
            fixed(timeMs = 0, mode = DanmakuMode.Bottom, text = "底部常驻"),
            scroll(timeMs = 500, text = "滚动"),
        )

        val layout = layout(items, laneCount = 1)

        // 唯一轨道被固定弹幕占着：宁可丢弃滚动弹幕，也不能叠字
        assertEquals(1, layout.items.size)
        assertEquals(DanmakuMode.Bottom, layout.items.single().item.mode)
    }

    @Test
    fun layout_scrollReusesLaneAfterFixedDanmakuExpires() {
        val items = listOf(
            fixed(timeMs = 0, mode = DanmakuMode.Top, text = "顶部"),
            scroll(timeMs = 20_000, text = "滚动"),
        )

        val layout = layout(items, laneCount = 1)

        assertEquals(2, layout.items.size)
        assertEquals(0, layout.items[1].laneIndex)
    }

    @Test
    fun layout_bottomDanmakuTakesLastRowAndKeepsScrollOffIt() {
        // 回归：行索引对三种模式是同一套空间（行 = 索引）。旧实现里底部弹幕固定在索引 0、
        // 绘制却贴着显示区下沿，滚动弹幕会被排到最后一行上从它身上穿过去。
        val items = listOf(
            fixed(timeMs = 0, mode = DanmakuMode.Bottom, text = "底部常驻"),
            scroll(timeMs = 100, text = "滚动"),
        )

        val layout = layout(items, laneCount = 2)

        assertEquals(2, layout.items.size)
        val bottom = layout.items.first { it.item.mode == DanmakuMode.Bottom }
        val scroll = layout.items.first { it.item.mode == DanmakuMode.Scroll }
        assertEquals("底部弹幕占最后一行", 1, bottom.laneIndex)
        assertFalse("滚动弹幕不得与存活的底部弹幕同行", bottom.laneIndex == scroll.laneIndex)
    }

    @Test
    fun layout_fixedDanmakuStacksFromTheirOwnEdge() {
        // 顶部从第一行往下排、底部从最后一行往上排，两者共用同一套行索引
        val items = listOf(
            fixed(timeMs = 0, mode = DanmakuMode.Bottom, text = "底一"),
            fixed(timeMs = 100, mode = DanmakuMode.Bottom, text = "底二"),
            fixed(timeMs = 200, mode = DanmakuMode.Top, text = "顶一"),
        )

        val layout = layout(items, laneCount = 3)

        assertEquals(3, layout.items.size)
        assertEquals(listOf(2, 1, 0), layout.items.map { it.laneIndex })
    }

    @Test
    fun sustainedMixedTraffic_respectsDensityAndPreventsCollisionsUntilExpiry() {
        val items = List(DANMAKU_ITEM_LIMIT) { i ->
            val time = i * 10L
            when (i % 47) {
                5 -> fixed(time, DanmakuMode.Top, "顶部")
                13 -> fixed(time, DanmakuMode.Bottom, "底部")
                else -> scroll(time, "弹".repeat(1 + i % 17))
            }
        }
        for (density in listOf(30, 100)) {
            val limit = danmakuMaxOnScreen(density)
            for (lanes in listOf(1, 4, 14, 29)) {
                val placed = layout(items, laneCount = lanes, maxOnScreen = limit)
                val peak = checkActiveLanes(placed, lanes)
                assertTrue(peak in 2..limit)
                if (lanes == 29) assertEquals(limit, peak)
                assertTrue(placed.items.last().endTimeMs >= items.last().timeMs)
            }
        }
    }

    @Test
    fun layout_respectsDensityLimit() {
        // 同一时刻 10 条，密度上限 2 → 只准入 2 条（与轨道数无关）
        val items = List(10) { index -> scroll(timeMs = 0, text = "密集$index") }

        val layout = layout(items, laneCount = 20, maxOnScreen = 2)

        assertEquals(2, layout.items.size)
    }

    @Test
    fun activeRange_returnsOnlyAliveItems() {
        val items = listOf(
            scroll(timeMs = 0, text = "a"),
            scroll(timeMs = 5_000, text = "b"),
            scroll(timeMs = 20_000, text = "c"),
        )
        val layout = layout(items, laneCount = 3)

        val atStart = layout.activeRange(0).toList()
        assertEquals(listOf(0), atStart)

        val atFiveSeconds = layout.activeRange(5_000).toList()
        assertEquals(listOf(0, 1), atFiveSeconds)

        // 早于第一条：空
        assertEquals(0, layout.activeRange(-1_000).count())
    }

    @Test
    fun activeRange_extendsPastLastItemLife() {
        val items = listOf(scroll(timeMs = 0, text = "only"))
        val layout = layout(items, laneCount = 1)
        val endTime = layout.items.single().endTimeMs

        assertTrue(layout.activeRange(endTime - 1).count() > 0)
        assertEquals(0, layout.activeRange(endTime + 10_000).count())
    }

    @Test
    fun speedPercent_shortensLifeAndIncreasesSpeed() {
        val slow = layout(listOf(scroll(0, "x")), laneCount = 1, speedPercent = 50)
        val fast = layout(listOf(scroll(0, "x")), laneCount = 1, speedPercent = 200)

        assertTrue(fast.items[0].speedPxPerMs > slow.items[0].speedPxPerMs)
        assertTrue(fast.items[0].endTimeMs < slow.items[0].endTimeMs)
    }

    @Test
    fun layout_denseStream_neverOverlapsWithinSameLane() {
        // 属性测试：同轨任意两条，存活交叠期内不得出现水平重叠（x 区间相交）
        val items = mutableListOf<DanmakuItem>()
        var t = 0L
        var index = 0
        // 10 秒内每秒 40 条（贴近热门剧集片头/片尾的爆发密度），文本长度 4~24 字
        while (t < 10_000L) {
            val length = 4 + (index * 7) % 21
            items += scroll(timeMs = t, text = "弹".repeat(length))
            index += 1
            t += 25L
        }
        checkActiveLanes(layout(items, laneCount = 5, maxOnScreen = 80), lanes = 5)
    }

    private fun checkActiveLanes(layout: DanmakuLayout, lanes: Int): Int {
        val active = ArrayDeque<DanmakuLayoutItem>()
        var peak = 0
        var checkedPairs = 0
        for (next in layout.items) {
            while (active.isNotEmpty() && active.first().endTimeMs <= next.startTimeMs) active.removeFirst()
            assertTrue(next.laneIndex in 0 until lanes)
            for (prior in active) {
                if (prior.laneIndex != next.laneIndex) continue
                assertEquals(DanmakuMode.Scroll, prior.item.mode)
                assertEquals(DanmakuMode.Scroll, next.item.mode)
                checkedPairs += 1
                // 两条都匀速向左，共存区间首尾均无相交则中间也不会相交。
                for (time in listOf(next.startTimeMs, prior.endTimeMs)) {
                    val right = viewWidth - (time - prior.startTimeMs) * prior.speedPxPerMs + prior.textWidthPx
                    val left = viewWidth - (time - next.startTimeMs) * next.speedPxPerMs
                    assertTrue("同轨重叠 lane=${next.laneIndex} t=$time", right <= left)
                }
            }
            active.addLast(next)
            peak = maxOf(peak, active.size)
        }
        assertTrue("没有形成同轨共存样本", checkedPairs > 0)
        return peak
    }

    @Test
    fun idleWakeFollowsBirthExpiryAndTheNextGap() {
        val layout = layout(listOf(
            fixed(1_000, DanmakuMode.Top, "固定"),
            scroll(20_000, "滚动"),
        ), laneCount = 2)
        assertEquals(1_000, layout.nextChangeTimeMs(0))
        assertEquals(9_000, layout.nextChangeTimeMs(1_000))
        assertEquals(20_000, layout.nextChangeTimeMs(9_000))
        assertEquals(28_000, layout.nextChangeTimeMs(20_000))
        assertNull(layout.nextChangeTimeMs(28_000))
    }

    @Test
    fun nextChangeChoosesEarlierBirthOrExpiryAndIgnoresExpiredCandidates() {
        // A long lifetime leaves the already expired first item inside activeRange.
        val items = listOf(
            DanmakuLayoutItem(fixed(0, DanmakuMode.Bottom, "过期"), 0, 40f, 0f, 0, 500),
            DanmakuLayoutItem(fixed(100, DanmakuMode.Top, "仍在"), 1, 40f, 0f, 100, 4_000),
            DanmakuLayoutItem(scroll(2_000, "随后"), 2, 40f, 1f, 2_000, 3_000),
        )
        val layout = DanmakuLayout(items, 4_000)
        assertEquals(2_000, layout.nextChangeTimeMs(1_000))
        assertEquals(3_000, layout.nextChangeTimeMs(2_000))
        assertEquals(4_000, layout.nextChangeTimeMs(3_000))
        assertNull(layout.nextChangeTimeMs(4_000))
        // Backward seeks query the same immutable layout at the new time.
        assertEquals(100, layout.nextChangeTimeMs(0))
        assertNull(DanmakuLayout(emptyList(), 0).nextChangeTimeMs(0))
    }

    private fun layout(
        items: List<DanmakuItem>,
        laneCount: Int,
        speedPercent: Int = 100,
        maxOnScreen: Int = 80,
    ) = layoutDanmaku(
        items = items,
        viewWidthPx = viewWidth,
        laneCount = laneCount,
        textSizePx = textSize,
        speedPercent = speedPercent,
        maxOnScreen = maxOnScreen,
        // 固定测量：每个字符 20px，保证测试确定
        textWidthOf = { text -> text.length * 20f },
    )

    private fun scroll(timeMs: Long, text: String) = DanmakuItem(
        id = "s$timeMs$text",
        timeMs = timeMs,
        text = text,
        mode = DanmakuMode.Scroll,
        colorArgb = 0xFFFFFFFF.toInt(),
    )

    private fun fixed(timeMs: Long, mode: DanmakuMode, text: String) = DanmakuItem(
        id = "f$timeMs$text",
        timeMs = timeMs,
        text = text,
        mode = mode,
        colorArgb = 0xFFFFFFFF.toInt(),
    )
}
