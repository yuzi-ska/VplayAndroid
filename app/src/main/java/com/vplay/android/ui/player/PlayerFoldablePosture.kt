/*
 * 创建时间：2026-11-25 13:30:00
 *
 * 折叠屏姿态状态机与方向策略：统一收口 Jetpack WindowManager 的 FoldingFeature 采集、
 * 150ms 临界角防抖、Tabletop 悬停上下分屏判定以及大屏/折叠屏播放页方向策略。
 *
 * 设计边界：
 * - 纯判定逻辑不依赖 Android 运行时对象，全部经 JVM 单元测试覆盖（大折/小折/书本/展平/合盖/
 *   PiP/多窗口/手动覆盖与复位）。
 * - Activity 级采集必须传入真实 Activity 实例并在 STARTED 生命周期内收集，兼容小米/OPPO/vivo/
 *   荣耀/三星/华为等 OEM 底层 androidx.window.extensions 桥接。
 */

package com.vplay.android.ui.player

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.vplay.android.core.log.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map

private const val FOLDABLE_TAG = "PlayerFoldable"

/** 上下分区各自的最小可用高度（dp）：防止多窗口、小窗或国产系统悬停缩屏后二次切分压扁画面 */
internal const val TABLETOP_MIN_PANE_HEIGHT_DP = 180

/** 折叠屏大屏自然方向门槛（dp），对齐 Android 大屏断点与 Android 16 忽略固定方向阈值 */
internal const val FOLDABLE_LARGE_SCREEN_SW_DP = 600

/** 铰链临界角（如 30°/150°）附近状态抖动的防抖窗口 */
private const val FOLDABLE_TRANSITION_DEBOUNCE_MS = 150L

internal enum class FoldablePostureState {
    NONE,
    FLAT,
    HALF_OPENED,
}

internal enum class FoldableOrientation {
    HORIZONTAL,
    VERTICAL,
}

internal data class FoldableFeatureSnapshot(
    val state: FoldablePostureState,
    val orientation: FoldableOrientation,
    val hingeTopPx: Int,
    val hingeBottomPx: Int,
    val isSeparating: Boolean,
)

internal sealed interface PlayerFoldableMode {
    data object Standard : PlayerFoldableMode

    /**
     * 水平悬停上下分屏：上半屏高度 = [hingeTopPx]，折痕避让带 = [hingeTopPx]..[hingeBottomPx]，
     * 下半屏从 [hingeBottomPx] 到底部。兼容 0px 柔性软折痕与 >0px 物理铰链缝隙。
     */
    data class Tabletop(
        val hingeTopPx: Int,
        val hingeBottomPx: Int,
    ) : PlayerFoldableMode {
        val hingeHeightPx: Int get() = (hingeBottomPx - hingeTopPx).coerceAtLeast(0)
    }
}

internal fun isPhysicalHorizontalHalfOpened(feature: FoldableFeatureSnapshot?): Boolean =
    feature != null &&
        feature.state == FoldablePostureState.HALF_OPENED &&
        feature.orientation == FoldableOrientation.HORIZONTAL

internal fun resolvePlayerFoldableMode(
    feature: FoldableFeatureSnapshot?,
    windowHeightPx: Int,
    minPaneHeightPx: Int,
    isInPictureInPictureMode: Boolean,
    isInMultiWindowMode: Boolean,
    manualFullscreenOverride: Boolean,
    debugSimulatedTabletop: Boolean = false,
): PlayerFoldableMode {
    if (isInPictureInPictureMode || isInMultiWindowMode) {
        return PlayerFoldableMode.Standard
    }
    if (manualFullscreenOverride) {
        return PlayerFoldableMode.Standard
    }
    if (windowHeightPx <= 0 || minPaneHeightPx <= 0) {
        return PlayerFoldableMode.Standard
    }

    if (debugSimulatedTabletop) {
        val mid = windowHeightPx / 2
        return if (mid >= minPaneHeightPx && (windowHeightPx - mid) >= minPaneHeightPx) {
            PlayerFoldableMode.Tabletop(hingeTopPx = mid, hingeBottomPx = mid)
        } else {
            PlayerFoldableMode.Standard
        }
    }

    val horizontalHalfOpened = feature?.takeIf(::isPhysicalHorizontalHalfOpened)
        ?: return PlayerFoldableMode.Standard

    val safeTop = horizontalHalfOpened.hingeTopPx.coerceIn(0, windowHeightPx)
    val safeBottom = horizontalHalfOpened.hingeBottomPx.coerceIn(safeTop, windowHeightPx)
    val bottomHeight = windowHeightPx - safeBottom
    return if (safeTop >= minPaneHeightPx && bottomHeight >= minPaneHeightPx) {
        PlayerFoldableMode.Tabletop(hingeTopPx = safeTop, hingeBottomPx = safeBottom)
    } else {
        PlayerFoldableMode.Standard
    }
}

// 跨内外屏时释放方向锁，同屏旋转和半折保留用户选择。
@Composable
internal fun rememberPlayerOrientationOverride(allowNaturalOrientation: Boolean) =
    remember(allowNaturalOrientation) { mutableStateOf<Boolean?>(null) }

/**
 * 旋转按钮点击后的手动方向覆盖状态：
 * - 普通直板机：在横屏/竖屏间交替切换；
 * - 折叠屏/大屏：首次点击进入与当前方向相反的手动锁，再次点击复位为 null（UNSPECIFIED），
 *   避免切回竖屏后永久锁死方向而阻断大折叠横放自然进入悬停态。
 */
internal fun nextManualLandscapeOverride(
    allowNaturalOrientation: Boolean,
    currentEffectiveLandscape: Boolean,
    currentManualOverride: Boolean?,
): Boolean? = if (allowNaturalOrientation && currentManualOverride != null) {
    null
} else {
    !currentEffectiveLandscape
}

/**
 * 手动「切回全屏」只在当前这次半折悬停期间有效；一旦设备展平（离开水平半折态且非 Debug 模拟）
 * 自动复位，确保下次重新半折时能再次自动进入上下分屏。
 */
internal fun shouldResetManualFullscreenOverride(
    feature: FoldableFeatureSnapshot?,
    debugSimulatedTabletop: Boolean,
): Boolean = !debugSimulatedTabletop && !isPhysicalHorizontalHalfOpened(feature)

/**
 * 折叠屏展开态或大屏播放页放开为 UNSPECIFIED（遵守系统自动旋转开关），让大折叠横放即可自然
 * 触发水平折痕进入 Tabletop；直板机与合盖小屏维持默认竖屏。
 */
internal fun shouldAllowNaturalPlayerOrientation(
    hasFoldingFeature: Boolean,
    smallestScreenWidthDp: Int,
): Boolean = hasFoldingFeature || smallestScreenWidthDp >= FOLDABLE_LARGE_SCREEN_SW_DP

internal fun formatFoldableDiagnostic(
    feature: FoldableFeatureSnapshot?,
    windowWidthPx: Int,
    windowHeightPx: Int,
    isInPictureInPictureMode: Boolean,
    isInMultiWindowMode: Boolean,
    manualFullscreenOverride: Boolean,
    debugSimulatedTabletop: Boolean,
    resolvedMode: PlayerFoldableMode,
): String {
    val featureDesc = if (feature == null) {
        "none"
    } else {
        "${feature.state}/${feature.orientation}[${feature.hingeTopPx}..${feature.hingeBottomPx},sep=${feature.isSeparating}]"
    }
    val modeDesc = when (resolvedMode) {
        PlayerFoldableMode.Standard -> "Standard"
        is PlayerFoldableMode.Tabletop -> "Tabletop(${resolvedMode.hingeTopPx}..${resolvedMode.hingeBottomPx})"
    }
    return "feature=$featureDesc, window=${windowWidthPx}x$windowHeightPx, " +
        "pip=$isInPictureInPictureMode, multiWindow=$isInMultiWindowMode, " +
        "manualFull=$manualFullscreenOverride, debugSim=$debugSimulatedTabletop -> $modeDesc"
}

internal fun FoldingFeature.toFoldableSnapshot(): FoldableFeatureSnapshot =
    FoldableFeatureSnapshot(
        state = when (state) {
            FoldingFeature.State.FLAT -> FoldablePostureState.FLAT
            FoldingFeature.State.HALF_OPENED -> FoldablePostureState.HALF_OPENED
            else -> FoldablePostureState.NONE
        },
        orientation = when (orientation) {
            FoldingFeature.Orientation.HORIZONTAL -> FoldableOrientation.HORIZONTAL
            else -> FoldableOrientation.VERTICAL
        },
        hingeTopPx = bounds.top,
        hingeBottomPx = bounds.bottom,
        isSeparating = isSeparating,
    )

@Composable
internal fun rememberPlayerFoldableSnapshot(activity: Activity?): FoldableFeatureSnapshot? {
    val lifecycleOwner = LocalLifecycleOwner.current
    var snapshot by remember(activity) { mutableStateOf<FoldableFeatureSnapshot?>(null) }

    LaunchedEffect(activity, lifecycleOwner) {
        if (activity == null) {
            snapshot = null
            return@LaunchedEffect
        }
        val tracker = WindowInfoTracker.getOrCreate(activity)
        var hasEmittedInitial = false
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            tracker.windowLayoutInfo(activity)
                .map { layoutInfo ->
                    layoutInfo.displayFeatures
                        .filterIsInstance<FoldingFeature>()
                        .firstOrNull()
                        ?.toFoldableSnapshot()
                }
                .collectLatest { next ->
                    if (!hasEmittedInitial) {
                        hasEmittedInitial = true
                        snapshot = next
                    } else if (next != snapshot) {
                        delay(FOLDABLE_TRANSITION_DEBOUNCE_MS)
                        snapshot = next
                    }
                }
        }
    }
    return snapshot
}

@Composable
internal fun LogFoldablePostureChanges(
    feature: FoldableFeatureSnapshot?,
    windowWidthPx: Int,
    windowHeightPx: Int,
    isInPictureInPictureMode: Boolean,
    isInMultiWindowMode: Boolean,
    manualFullscreenOverride: Boolean,
    debugSimulatedTabletop: Boolean,
    resolvedMode: PlayerFoldableMode,
) {
    val diagnostic = remember(
        feature,
        windowWidthPx,
        windowHeightPx,
        isInPictureInPictureMode,
        isInMultiWindowMode,
        manualFullscreenOverride,
        debugSimulatedTabletop,
        resolvedMode,
    ) {
        formatFoldableDiagnostic(
            feature = feature,
            windowWidthPx = windowWidthPx,
            windowHeightPx = windowHeightPx,
            isInPictureInPictureMode = isInPictureInPictureMode,
            isInMultiWindowMode = isInMultiWindowMode,
            manualFullscreenOverride = manualFullscreenOverride,
            debugSimulatedTabletop = debugSimulatedTabletop,
            resolvedMode = resolvedMode,
        )
    }
    LaunchedEffect(diagnostic) {
        if (windowWidthPx > 0 && windowHeightPx > 0) {
            Logger.w(FOLDABLE_TAG, diagnostic)
        }
    }
}
