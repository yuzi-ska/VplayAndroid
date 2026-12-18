/*
 * 创建时间：2026-06-24 18:00:00
 *
 * Vplay MainActivity：平台启动入口，负责会话启动判断和 PiP 生命周期；Compose 根编排下沉到 VplayApp。
 *
 * PiP 实现关键：
 * - API 31+：按真实播放状态切换 setAutoEnterEnabled，系统自动处理 onUserLeaveHint
 * - API 26-30：手动在 onUserLeaveHint 中调用 enterPictureInPictureMode()
 * - 安全检查：player.videoSize != VideoSize.UNKNOWN 时才设置宽高比
 * - Manifest 配置：已有 supportsPictureInPicture=true + configChanges
 * - PiP 模式监听：通知 UI 隐藏播放控制界面
 *
 * Edge-to-Edge：非播放页 enableEdgeToEdge；播放中沉浸隐藏系统栏，片尾再显示。
 *
 * SplashScreen 实现：
 * - 使用 androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen()
 * - 在 super.onCreate() 之前调用，确保启动时显示
 * - XML 主题中配置 postSplashScreenTheme 切换到 VplayTheme
 *
 * 为什么不在 Composable 中直接处理：
 * - PiP 是 Activity 级别的 API，需要在 Activity 生命周期方法中处理
 * - setVideoSize 用于暂存视频尺寸供 PiP 参数构建使用
 */

package com.vplay.android

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.graphics.Color as AndroidColor
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.window.layout.WindowMetricsCalculator
import com.vplay.android.core.di.AppContainer
import com.vplay.android.core.network.authoredMessageOrFallback
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.settings.DEFAULT_MONET_COLOR_ENABLED
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.ui.components.ErrorState
import com.vplay.android.ui.components.effectiveDisplaySmallestWidthDp
import com.vplay.android.ui.components.resolveMainUiOrientation
import com.vplay.android.ui.navigation.Routes
import com.vplay.android.ui.navigation.VplayApp
import com.vplay.android.ui.theme.VplayTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var videoWidth = 0
    private var videoHeight = 0
    private var videoSourceRectHint: android.graphics.Rect? = null
    private var isPictureInPicturePlaybackActive = false
    private var isPlaybackUiActive = false
    private var isPlaybackEndedChrome = false
    private var preferredWindowColorMode = ActivityInfo.COLOR_MODE_DEFAULT
    // PiP 模式监听器列表：通知 UI 状态变化
    private val pictureInPictureModeListeners = mutableListOf<(Boolean) -> Unit>()

    // 外部可观察的 PiP 与多窗口状态
    var isInPiPMode by mutableStateOf(false)
        private set
    var isInMultiWindowModeState by mutableStateOf(false)
        private set

    private lateinit var appContainer: AppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        // SplashScreen 必须在 super.onCreate() 之前调用
        val splashScreen = installSplashScreen()
        var startupState by mutableStateOf<StartupState>(StartupState.CheckingSession)
        var initialMonetColorEnabled by mutableStateOf(DEFAULT_MONET_COLOR_ENABLED)
        splashScreen.setKeepOnScreenCondition {
            startupState is StartupState.CheckingSession
        }

        enableEdgeToEdge()

        super.onCreate(savedInstanceState)
        isInMultiWindowModeState = isInMultiWindowMode
        applyMainUiOrientation(currentDisplaySmallestWidthDp(resources.configuration))
        // 记录默认色域，播放结束后恢复，避免全应用长期处于 HDR 窗口模式
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            preferredWindowColorMode = window.colorMode
        }

        // 获取 AppContainer
        appContainer = (application as VplayApplication).container

        fun loadStartupState() {
            lifecycleScope.launch {
                // 启动期先在 IO 预热 deviceId / 图片缓存上限并读全局莫奈开关，首帧零主线程 runBlocking
                runCatchingCancellable { appContainer.warmUp() }
                initialMonetColorEnabled = runCatchingCancellable {
                    appContainer.settingsStore.monetColorEnabled()
                }.getOrDefault(DEFAULT_MONET_COLOR_ENABLED)
                startupState = resolveStartupState(appContainer.sessionRepository)
            }
        }
        loadStartupState()

        // API 31+ 开启自动 PiP
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setPictureInPictureParams(
                PictureInPictureParams.Builder()
                    .setAutoEnterEnabled(false)
                    .setSeamlessResizeEnabled(true)
                    .build()
            )
        }

        setContent {
            val monetColorEnabled by appContainer.settingsStore.monetColorEnabledFlow
                .collectAsStateWithLifecycle(initialValue = initialMonetColorEnabled)
            VplayTheme(dynamicColor = monetColorEnabled) {
                when (val currentStartupState = startupState) {
                    StartupState.CheckingSession -> Unit
                    is StartupState.Error -> {
                        ErrorState(
                            message = currentStartupState.message,
                            onRetry = { loadStartupState() },
                        )
                    }
                    is StartupState.Ready -> {
                        VplayApp(
                            appContainer = appContainer,
                            startDestination = currentStartupState.startDestination,
                        )
                    }
                }
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()

        // API 26-30 手动进入 PiP
        if (
            Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S &&
            shouldEnterPictureInPicture(isPictureInPicturePlaybackActive, isInPiPMode)
        ) {
            tryEnterPictureInPicture()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        this.isInPiPMode = isInPictureInPictureMode

        // 通知所有监听器
        pictureInPictureModeListeners.forEach { it(isInPictureInPictureMode) }
    }

    override fun onMultiWindowModeChanged(
        isInMultiWindowMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        this.isInMultiWindowModeState = isInMultiWindowMode
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isPlaybackUiActive) {
            applyMainUiOrientation(currentDisplaySmallestWidthDp(newConfig))
        } else if (shouldReapplyPlaybackImmersiveChrome(isPlaybackUiActive, isPlaybackEndedChrome)) {
            applyPlaybackImmersiveChrome()
            window.decorView.requestApplyInsets()
            window.decorView.post {
                if (!isDestroyed && shouldReapplyPlaybackImmersiveChrome(isPlaybackUiActive, isPlaybackEndedChrome)) {
                    window.decorView.requestApplyInsets()
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && shouldReapplyPlaybackImmersiveChrome(isPlaybackUiActive, isPlaybackEndedChrome)) {
            applyPlaybackImmersiveChrome()
            window.decorView.requestApplyInsets()
        }
    }

    internal fun currentDisplaySmallestWidthDp(config: Configuration = resources.configuration): Int {
        val maxBounds = runCatching {
            WindowMetricsCalculator.getOrCreate().computeMaximumWindowMetrics(this).bounds
        }.getOrNull()
        val density = config.densityDpi.takeIf { it > 0 }?.let { it / 160f } ?: resources.displayMetrics.density
        return effectiveDisplaySmallestWidthDp(
            configSmallestScreenWidthDp = config.smallestScreenWidthDp,
            maxWindowWidthPx = maxBounds?.width() ?: 0,
            maxWindowHeightPx = maxBounds?.height() ?: 0,
            density = density,
        )
    }

    private fun applyMainUiOrientation(smallestScreenWidthDp: Int) {
        val target = resolveMainUiOrientation(smallestScreenWidthDp)
        if (requestedOrientation != target) {
            requestedOrientation = target
        }
    }

    /**
     * 添加 PiP 模式监听器
     */
    fun addPictureInPictureModeListener(listener: (Boolean) -> Unit) {
        pictureInPictureModeListeners.add(listener)
    }

    /**
     * 移除 PiP 模式监听器
     */
    fun removePictureInPictureModeListener(listener: (Boolean) -> Unit) {
        pictureInPictureModeListeners.remove(listener)
    }

    fun setPictureInPicturePlaybackActive(active: Boolean) {
        if (isPictureInPicturePlaybackActive == active) {
            return
        }
        isPictureInPicturePlaybackActive = active
        // 播放中切到 HDR 色域，便于 HDR/杜比直连内容上屏；停止后恢复默认
        updatePlaybackDisplayMode(active && videoWidth > 0 && videoHeight > 0)
        updatePictureInPictureParams()
    }

    /** 退出播放页恢复主界面方向策略（手机竖屏、大屏/折叠屏展开态 UNSPECIFIED）。 */
    fun setPlaybackUiActive(active: Boolean) {
        isPlaybackUiActive = active
        isPlaybackEndedChrome = false
        if (active) {
            applyPlaybackImmersiveChrome()
        } else {
            videoSourceRectHint = null
            applyMainUiOrientation(currentDisplaySmallestWidthDp(resources.configuration))
            restoreMainUiChrome()
        }
    }

    /**
     * 片尾：退出沉浸并恢复主界面系统栏外观（图标/edge-to-edge/色域）。
     * 重新起播：再进沉浸。
     * 若不恢复 appearance + colorMode，系统栏会继续按播放器深色采样，主界面浅色主题图标/栏色错乱。
     * 悬停态片尾传 [keepCurrentOrientation] = true，避免把横置悬停的大折叠强行扭回竖屏。
     */
    fun setPlaybackEndedChrome(ended: Boolean, keepCurrentOrientation: Boolean = false) {
        if (!shouldApplyPlaybackEndedChrome(isPlaybackUiActive)) return
        isPlaybackEndedChrome = ended
        if (ended) {
            if (!keepCurrentOrientation) {
                applyMainUiOrientation(currentDisplaySmallestWidthDp(resources.configuration))
            }
            restoreMainUiChrome(forceDarkBackground = true)
        } else {
            applyPlaybackImmersiveChrome()
        }
    }

    /**
     * 播放中沉浸：官方 Hide system bars for immersive mode。
     * 使用 WindowInsetsControllerCompat.hide(systemBars) + TRANSIENT_BY_SWIPE。
     * 见 https://developer.android.com/develop/ui/views/layout/immersive
     */
    private fun applyPlaybackImmersiveChrome() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // 系统栏区域显式涂黑：hide 被系统撤销（通知栏下拉等 transient 场景）或 API 29- 上
        // insets 归零不及时时，状态栏/导航栏区域不再露出透明窗口背景或主题浅色，与播放器黑底一体
        window.statusBarColor = AndroidColor.BLACK
        window.navigationBarColor = AndroidColor.BLACK
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        // 视频深底：状态栏图标浅色（isAppearanceLightStatusBars=false）
        // 官方：edge-to-edge 下需手动维护图标对比度
        // https://developer.android.com/develop/ui/views/layout/edge-to-edge#system-bar-icons
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    /**
     * 离开播放/片尾：恢复主界面系统栏「采样」结果。
     *
     * 官方要求：
     * 1) immersive 退出后 show(systemBars)
     * 2) enableEdgeToEdge 会按主题调整系统图标/scrim（auto 检测日夜）
     *    https://developer.android.com/develop/ui/views/layout/edge-to-edge
     * 3) SystemBarStyle.auto 在 API 29+ 状态栏透明，导航栏 3 键模式可有平台 scrim
     *    https://developer.android.com/reference/androidx/activity/SystemBarStyle
     *
     * 若只 show 栏而不 re-enableEdgeToEdge / 不改 appearance，会一直沿用播放态深色图标采样。
     * 另需退出 COLOR_MODE_HDR，否则窗口色域仍按播放器采样。
     */
    private fun restoreMainUiChrome(forceDarkBackground: Boolean = false) {
        if (!forceDarkBackground) {
            // SystemBarStyle.auto：按平台/AppCompat/Compose 标准暗色检测重建栏样式与图标对比度
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(
                    lightScrim = AndroidColor.TRANSPARENT,
                    darkScrim = AndroidColor.TRANSPARENT,
                ),
                navigationBarStyle = SystemBarStyle.auto(
                    lightScrim = AndroidColor.argb(0xe6, 0xFF, 0xFF, 0xFF),
                    darkScrim = AndroidColor.argb(0x80, 0x1b, 0x1b, 0x1b),
                ),
            )
        }

        val syncAppearance: () -> Unit = {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.show(WindowInsetsCompat.Type.systemBars())
            val night =
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
            // 片尾仍停留在黑底播放页时强制保留浅色图标（isAppearanceLight*=false），离开播放页再按系统日夜恢复
            val lightBars = shouldUseLightSystemBarAppearance(
                isNightMode = night,
                forceDarkBackground = forceDarkBackground,
            )
            controller.isAppearanceLightStatusBars = lightBars
            controller.isAppearanceLightNavigationBars = lightBars
        }
        syncAppearance()
        window.decorView.post {
            val stillValid = if (forceDarkBackground) {
                isPlaybackUiActive && isPlaybackEndedChrome
            } else {
                !isPlaybackUiActive
            }
            if (!isDestroyed && stillValid) {
                syncAppearance()
            }
        }

        updatePlaybackDisplayMode(false)
    }

    /** 播放器横屏是 Activity 内的临时全屏状态，不依赖物理传感器或系统自动旋转开关。 */
    fun setPlayerLandscape(landscape: Boolean) {
        requestedOrientation = playerOrientationForFullscreen(landscape)
    }

    /**
     * 播放页方向策略：大屏/折叠屏默认 UNSPECIFIED（遵守系统自动旋转开关，便于横放进入悬停态），
     * 普通直板机与合盖小屏维持默认竖屏；用户显式点击旋转按钮后按手动覆盖方向生效。
     */
    fun setPlayerOrientationPolicy(
        allowNaturalOrientation: Boolean,
        manualLandscapeOverride: Boolean?,
    ) {
        val target = resolvePlayerRequestedOrientation(
            allowNaturalOrientation = allowNaturalOrientation,
            manualLandscapeOverride = manualLandscapeOverride,
        )
        if (requestedOrientation != target) {
            requestedOrientation = target
            if (shouldReapplyPlaybackImmersiveChrome(isPlaybackUiActive, isPlaybackEndedChrome)) {
                applyPlaybackImmersiveChrome()
                window.decorView.requestApplyInsets()
            }
        }
    }

    /**
     * 设置视频尺寸，用于 PiP 宽高比配置（自动钳位到系统 [0.41841, 2.39]，避免 2.40:1 宽银幕电影静默失效）
     */
    fun setVideoSize(width: Int, height: Int) {
        videoWidth = width
        videoHeight = height
        updatePlaybackDisplayMode(isPictureInPicturePlaybackActive && width > 0 && height > 0)
        updatePictureInPictureParams()
    }

    /** 记录视频窗口在屏幕中的矩形区域，供 Android 12+ 自动 PiP 平滑缩窗过渡。 */
    fun setVideoSourceRectHint(rect: android.graphics.Rect?) {
        val normalized = rect?.takeIf { !it.isEmpty }
        if (videoSourceRectHint == normalized) return
        videoSourceRectHint = normalized
        updatePictureInPictureParams()
    }

    /**
     * 播放窗口显示模式：HDR 片源需要窗口 COLOR_MODE_HDR，否则常见黑屏有声。
     * 仅在有效视频尺寸且播放活跃时开启，避免影响其它页面。
     */
    private fun updatePlaybackDisplayMode(enableHdrWindow: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }
        try {
            val targetMode = if (enableHdrWindow) {
                ActivityInfo.COLOR_MODE_HDR
            } else {
                preferredWindowColorMode
            }
            // 退出播放时即使当前已是 default 也再写一次，避免 ROM 缓存仍按 HDR 采样
            if (window.colorMode != targetMode || !enableHdrWindow) {
                window.colorMode = targetMode
            }
            if (enableHdrWindow) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } catch (_: Exception) {
            // 部分机型/模拟器不支持 HDR 色域切换，忽略后仍尝试普通解码路径
        }
    }

    private fun updatePictureInPictureParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return
        }
        try {
            val builder = PictureInPictureParams.Builder()
                .setAutoEnterEnabled(isPictureInPicturePlaybackActive)
                .setSeamlessResizeEnabled(true)
            clampPictureInPictureAspectRatioPair(videoWidth, videoHeight)?.let { (num, den) ->
                builder.setAspectRatio(Rational(num, den))
            }
            videoSourceRectHint?.takeIf { !it.isEmpty }?.let { rect ->
                builder.setSourceRectHint(rect)
            }
            setPictureInPictureParams(builder.build())
        } catch (e: Exception) {
            // PiP 参数可能因系统比例限制失败，保持当前参数比中断播放更稳。
        }
    }

    /**
     * 尝试进入 PiP 模式
     */
    private fun tryEnterPictureInPicture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val builder = PictureInPictureParams.Builder()
                clampPictureInPictureAspectRatioPair(videoWidth, videoHeight)?.let { (num, den) ->
                    builder.setAspectRatio(Rational(num, den))
                }
                videoSourceRectHint?.takeIf { !it.isEmpty }?.let { rect ->
                    builder.setSourceRectHint(rect)
                }
                enterPictureInPictureMode(builder.build())
            } catch (e: Exception) {
                // 忽略 PiP 进入失败（如系统不支持、当前 Activity 不允许等）
            }
        }
    }
}

/**
 * 播放器全屏方向只描述当前 Activity 的画面状态：横屏不跟随传感器，退出全屏固定恢复竖屏。
 */
internal fun playerOrientationForFullscreen(landscapeFullscreen: Boolean): Int =
    if (landscapeFullscreen) {
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    } else {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

internal fun resolvePlayerRequestedOrientation(
    allowNaturalOrientation: Boolean,
    manualLandscapeOverride: Boolean?,
): Int = when {
    manualLandscapeOverride != null -> playerOrientationForFullscreen(manualLandscapeOverride)
    allowNaturalOrientation -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
}

internal fun shouldEnterPictureInPicture(
    playbackActive: Boolean,
    alreadyInPictureInPicture: Boolean,
): Boolean = playbackActive && !alreadyInPictureInPicture

internal fun shouldReapplyPlaybackImmersiveChrome(
    playbackUiActive: Boolean,
    playbackEndedChrome: Boolean,
): Boolean = playbackUiActive && !playbackEndedChrome

internal fun shouldApplyPlaybackEndedChrome(playbackUiActive: Boolean): Boolean = playbackUiActive

internal fun shouldUseLightSystemBarAppearance(
    isNightMode: Boolean,
    forceDarkBackground: Boolean,
): Boolean = !forceDarkBackground && !isNightMode

private const val MIN_PIP_ASPECT_RATIO = 100f / 239f
private const val MAX_PIP_ASPECT_RATIO = 239f / 100f

/**
 * Android PiP 要求宽高比严格落在 [0.41841, 2.39] 之间；2.40:1 宽银幕电影或超长竖屏直接传原始尺寸会抛
 * IllegalArgumentException 导致自动画中画整条链路静默失效。这里先钳位再构造 Rational。
 */
internal fun clampPictureInPictureAspectRatioPair(width: Int, height: Int): Pair<Int, Int>? {
    if (width <= 0 || height <= 0) return null
    val ratio = width.toFloat() / height.toFloat()
    return when {
        ratio > MAX_PIP_ASPECT_RATIO -> 239 to 100
        ratio < MIN_PIP_ASPECT_RATIO -> 100 to 239
        else -> width to height
    }
}

internal sealed interface StartupState {
    data object CheckingSession : StartupState
    data class Ready(val startDestination: String) : StartupState
    data class Error(val message: String) : StartupState
}

internal suspend fun resolveStartupState(sessionRepository: SessionRepository): StartupState {
    return try {
        StartupState.Ready(startDestinationForSession(sessionRepository.loadSession()))
    } catch (e: Exception) {
        StartupState.Error(authoredMessageOrFallback(e.message, "会话读取失败，请重试"))
    }
}

internal fun startDestinationForSession(session: EmbySession?): String {
    return if (session == null) Routes.LOGIN else Routes.HOME
}
