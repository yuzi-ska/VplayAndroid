/*
 * 创建时间：2026-06-24 18:00:00
 *
 * Vplay 主题颜色定义：Material 3 Expressive 配色方案。
 *
 * 设计原则：
 * - 品牌色：VplayBlue (#0B64FE) 作为主色调
 * - Expressive 配色：优先尝试 expressiveLightColorScheme/expressiveDarkColorScheme
 * - 动态取色：Android 12+ (API 31+) 使用系统动态取色
 * - 降级方案：旧版本使用预设的 fallback 配色
 * - 明暗主题：分别定义完整的 light/dark 配色
 *
 * 为什么保留 fallback：
 * - expressive*ColorScheme 可能在当前 material3 版本不可用
 * - 编译失败时降级到标准 Material 3 配色，确保构建通过
 */

package com.vplay.android.ui.theme

import androidx.compose.ui.graphics.Color

val VplayBlue = Color(0xFF0B64FE)

// Material 3 标准配色作为 fallback（Expressive 不可用时使用）
val LightPrimary = Color(0xFF0B64FE)
val LightOnPrimary = Color(0xFFFFFFFF)
val LightPrimaryContainer = Color(0xFFD8E2FF)
val LightOnPrimaryContainer = Color(0xFF001C3B)
val LightSecondary = Color(0xFF555F71)
val LightOnSecondary = Color(0xFFFFFFFF)
val LightSecondaryContainer = Color(0xFFD9E3F9)
val LightOnSecondaryContainer = Color(0xFF121C2B)
val LightTertiary = Color(0xFF705575)
val LightOnTertiary = Color(0xFFFFFFFF)
val LightTertiaryContainer = Color(0xFFFAD8FC)
val LightOnTertiaryContainer = Color(0xFF28132E)
val LightError = Color(0xFFBA1A1A)
val LightOnError = Color(0xFFFFFFFF)
val LightErrorContainer = Color(0xFFFFDAD6)
val LightOnErrorContainer = Color(0xFF410002)
val LightBackground = Color(0xFFFDFCFF)
val LightOnBackground = Color(0xFF1A1C1E)
val LightSurface = Color(0xFFFDFCFF)
val LightOnSurface = Color(0xFF1A1C1E)
val LightSurfaceVariant = Color(0xFFE0E2EC)
val LightOnSurfaceVariant = Color(0xFF44474F)
val LightSurfaceDim = Color(0xFFD9DCE4)
val LightSurfaceBright = Color(0xFFFDFCFF)
val LightSurfaceContainerLowest = Color(0xFFFFFFFF)
val LightSurfaceContainerLow = Color(0xFFF5F7FC)
val LightSurfaceContainer = Color(0xFFEFF1F7)
val LightSurfaceContainerHigh = Color(0xFFE9ECF3)
val LightSurfaceContainerHighest = Color(0xFFE3E6EE)
val LightOutline = Color(0xFF74777F)
val LightOutlineVariant = Color(0xFFC4C6D0)
val LightInverseSurface = Color(0xFF2F3033)
val LightInverseOnSurface = Color(0xFFF1F0F4)
val LightInversePrimary = Color(0xFFADC6FF)

val DarkPrimary = Color(0xFFADC6FF)
val DarkOnPrimary = Color(0xFF00325F)
val DarkPrimaryContainer = Color(0xFF004987)
val DarkOnPrimaryContainer = Color(0xFFD8E2FF)
val DarkSecondary = Color(0xFFBCC7DC)
val DarkOnSecondary = Color(0xFF273041)
val DarkSecondaryContainer = Color(0xFF3E4759)
val DarkOnSecondaryContainer = Color(0xFFD9E3F9)
val DarkTertiary = Color(0xFFDDBCE0)
val DarkOnTertiary = Color(0xFF3F2844)
val DarkTertiaryContainer = Color(0xFF573E5C)
val DarkOnTertiaryContainer = Color(0xFFFAD8FC)
val DarkError = Color(0xFFFFB4AB)
val DarkOnError = Color(0xFF690005)
val DarkErrorContainer = Color(0xFF93000A)
val DarkOnErrorContainer = Color(0xFFFFDAD6)
val DarkBackground = Color(0xFF1A1C1E)
val DarkOnBackground = Color(0xFFE3E2E6)
val DarkSurface = Color(0xFF1A1C1E)
val DarkOnSurface = Color(0xFFE3E2E6)
val DarkSurfaceVariant = Color(0xFF44474F)
val DarkOnSurfaceVariant = Color(0xFFC4C6D0)
val DarkSurfaceDim = Color(0xFF111318)
val DarkSurfaceBright = Color(0xFF37393E)
val DarkSurfaceContainerLowest = Color(0xFF0C0E13)
val DarkSurfaceContainerLow = Color(0xFF191C20)
val DarkSurfaceContainer = Color(0xFF1E2025)
val DarkSurfaceContainerHigh = Color(0xFF282A2F)
val DarkSurfaceContainerHighest = Color(0xFF33353A)
val DarkOutline = Color(0xFF8E9099)
val DarkOutlineVariant = Color(0xFF44474F)
val DarkInverseSurface = Color(0xFFE3E2E6)
val DarkInverseOnSurface = Color(0xFF2F3033)
val DarkInversePrimary = Color(0xFF0B64FE)
