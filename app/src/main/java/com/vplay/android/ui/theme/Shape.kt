/*
 * 创建时间：2026-06-24 18:00:00
 *
 * Vplay 形状定义：按 frontdesign.md 的控件语义映射 Material 3 shapes。
 *
 * 设计原则：
 * - 控件/图标按钮：8dp 左右，保持清晰点击边界
 * - 标准按钮：10dp 左右，避免胶囊化
 * - 卡片：12dp，符合媒体集合卡片语义
 * - Sheet：16dp，保留更高层级的空间感
 *
 * 为什么不继续使用 24dp 卡片：
 * - 媒体库卡片是重复内容单元，过大圆角会弱化网格对齐和扫描效率
 * - frontdesign.md 将普通卡片半径定义在约 12dp
 */

package com.vplay.android.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

val VplayShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp),
)
