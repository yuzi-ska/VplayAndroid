/*
 * 创建时间：2026-06-24 18:00:00
 *
 * Vplay 卡片组件：统一的卡片样式封装。
 *
 * 设计原则：
 * - 使用 frontdesign.md 定义的卡片语义半径（12dp）
 * - 支持 ElevatedCard 和 OutlinedCard 两种变体
 * - 统一的 padding 默认值
 *
 * 为什么不用 MaterialTheme.shapes.large 兜底所有卡片：
 * - 卡片、按钮、sheet 的圆角语义不同，统一套 large 会让重复内容单元过度圆润
 * - 媒体库网格需要稳定边界，12dp 更符合集合视图的扫描效率
 */

package com.vplay.android.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CardElevation
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.OutlinedCard
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private val VPLAY_CARD_SHAPE = RoundedCornerShape(12.dp)

/**
 * Vplay Elevated 卡片：使用文档定义卡片半径的 ElevatedCard
 *
 * @param modifier Modifier
 * @param onClick 点击回调，null 时卡片不可点击
 * @param contentPadding 内容内边距，默认 16dp
 * @param colors CardColors
 * @param elevation CardElevation
 * @param content 卡片内容
 */
@Composable
fun VplayElevatedCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    colors: CardColors = CardDefaults.elevatedCardColors(),
    elevation: CardElevation = CardDefaults.elevatedCardElevation(),
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onClick != null) {
        ElevatedCard(
            onClick = onClick,
            modifier = modifier,
            shape = VPLAY_CARD_SHAPE,
            colors = colors,
            elevation = elevation,
        ) {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.padding(contentPadding),
                content = content,
            )
        }
    } else {
        ElevatedCard(
            modifier = modifier,
            shape = VPLAY_CARD_SHAPE,
            colors = colors,
            elevation = elevation,
        ) {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.padding(contentPadding),
                content = content,
            )
        }
    }
}

/**
 * Vplay Outlined 卡片：使用文档定义卡片半径的 OutlinedCard
 *
 * @param modifier Modifier
 * @param contentPadding 内容内边距，默认 16dp
 * @param colors CardColors
 * @param content 卡片内容
 */
@Composable
fun VplayOutlinedCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    colors: CardColors = CardDefaults.outlinedCardColors(),
    content: @Composable ColumnScope.() -> Unit,
) {
    OutlinedCard(
        modifier = modifier,
        shape = VPLAY_CARD_SHAPE,
        colors = colors,
    ) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.padding(contentPadding),
            content = content,
        )
    }
}
