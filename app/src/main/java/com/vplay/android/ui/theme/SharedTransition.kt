/*
 * 创建时间：2026-06-30 19:00:00
 *
 * 共享元素过渡作用域注入：SharedTransitionLayout 在 VplayApp 顶层提供 SharedTransitionScope，
 * 通过 CompositionLocal 向下传递，避免逐层参数透传。AnimatedVisibilityScope 由各 NavHost
 * composable 的 AnimatedContentScope 提供，仍按参数传到卡片/详情头。
 */

package com.vplay.android.ui.theme

import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.compositionLocalOf

// 顶层 SharedTransitionLayout 提供的作用域；未包裹时为 null，卡片/详情头降级为无共享动画
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }
