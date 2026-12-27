package com.vplay.android.ui.player

import android.view.View
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.common.FlagSet
import java.lang.reflect.Proxy
import com.vplay.android.ui.ComposeRobolectricHostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w840dp-h700dp")
class PlayerOptionSheetUiTest {

    @get:Rule(order = 0)
    val hostActivityRule = ComposeRobolectricHostActivityRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun progressSnapshot_usesOneReadPerEventBatch_andStopsPollingWhilePaused() {
        var reads = 0
        var play = true
        var listener: Player.Listener? = null
        val item = MediaItem.Builder().setMediaId("episode|vplay:1").build()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> item
                "getPlaybackState" -> Player.STATE_READY
                "getPlayWhenReady", "isPlaying" -> play
                "getCurrentPosition" -> (++reads).toLong() * 1000
                "getDuration", "getBufferedPosition" -> 90_000L
                "isCurrentMediaItemSeekable", "isCommandAvailable" -> true
                "addListener" -> { listener = args!![0] as Player.Listener; null }
                "removeListener" -> { listener = null; null }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args!![0]
                else -> null
            }
        } as Player
        var remembered = 0L
        var shown = 0L
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            shown = rememberPlayerPlaybackSnapshot(player) { id, position, ready ->
                assertEquals(item.mediaId, id)
                assertTrue(ready)
                remembered = position
            }.positionMs
        }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.runOnIdle {
            assertEquals(remembered, shown)
            assertTrue(remembered > 0L)
            play = false
            val before = reads
            listener!!.onEvents(player, Player.Events(FlagSet.Builder()
                .add(Player.EVENT_IS_PLAYING_CHANGED).add(Player.EVENT_PLAY_WHEN_READY_CHANGED).build()))
            assertEquals(before + 1, reads)
        }
        composeRule.mainClock.advanceTimeBy(100)
        val pausedReads = reads
        composeRule.mainClock.advanceTimeBy(1000)
        composeRule.runOnIdle {
            assertEquals(pausedReads, reads)
            assertEquals(remembered, shown)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun sideDrawer_reservesInsetsOnlyAtTheEdgesItTouches() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            MaterialTheme {
                PlayerOptionSheet(
                    title = "播放设置",
                    subtitle = "",
                    onDismiss = {},
                    presentation = PlayerOptionSheetPresentation.SideDrawer,
                ) {
                    Box(Modifier.fillMaxSize().testTag("drawer_inset_probe"))
                }
            }
        }

        val drawer = composeRule.onNodeWithTag(PLAYER_SIDE_DRAWER_TAG)
        val content = composeRule.onNodeWithTag("drawer_inset_probe")
        val bounds = drawer.fetchSemanticsNode().boundsInRoot
        val before = content.fetchSemanticsNode().boundsInRoot

        composeRule.runOnIdle {
            val cutout = WindowInsetsCompat.Type.displayCutout()
            val navigationBars = WindowInsetsCompat.Type.navigationBars()
            ViewCompat.dispatchApplyWindowInsets(
                view,
                WindowInsetsCompat.Builder()
                    .setInsets(cutout, Insets.of(96, 24, 0, 0))
                    .setVisible(cutout, true)
                    .setInsets(navigationBars, Insets.of(0, 0, 32, 20))
                    .setVisible(navigationBars, true)
                    .build(),
            )
        }

        assertEquals(bounds, drawer.fetchSemanticsNode().boundsInRoot)
        val after = content.fetchSemanticsNode().boundsInRoot
        assertEquals(before.left, after.left, 0.5f)
        assertEquals(before.top + 24f, after.top, 0.5f)
        assertEquals(before.right - 32f, after.right, 0.5f)
        assertEquals(before.bottom - 20f, after.bottom, 0.5f)
    }

    @Test
    fun sideDrawer_displaysContentAndDismissesOnScrimOrCloseButton() {
        var dismissCount = 0
        composeRule.setContent {
            MaterialTheme {
                PlayerOptionSheet(
                    title = "播放设置",
                    subtitle = "速度 / 画面比例 / 音频 / 自动连播",
                    onDismiss = { dismissCount += 1 },
                    presentation = PlayerOptionSheetPresentation.SideDrawer,
                ) {
                    Text("抽屉选项内容")
                }
            }
        }

        composeRule.onNodeWithTag(PLAYER_SIDE_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("播放设置").assertIsDisplayed()
        composeRule.onNodeWithText("抽屉选项内容").assertIsDisplayed()

        // 点击抽屉内部不关闭
        composeRule.onNodeWithTag(PLAYER_SIDE_DRAWER_TAG).performClick()
        assertEquals(0, dismissCount)

        // 点击左侧遮罩关闭
        composeRule.onNodeWithTag(PLAYER_SIDE_DRAWER_SCRIM_TAG).performClick()
        assertEquals(1, dismissCount)

        // 点击关闭图标关闭
        composeRule.onNodeWithContentDescription("关闭").performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    fun sideDrawer_ignoresSwipesOnScrimAndHorizontalDragCrossingOutOfDrawer() {
        var dismissCount = 0
        composeRule.setContent {
            MaterialTheme {
                PlayerOptionSheet(
                    title = "播放设置",
                    subtitle = "速度 / 画面比例 / 音频 / 自动连播",
                    onDismiss = { dismissCount += 1 },
                    presentation = PlayerOptionSheetPresentation.SideDrawer,
                ) {
                    Row(
                        modifier = Modifier
                            .testTag("drawer_horizontal_chips")
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        listOf("自适应", "拉伸", "裁剪铺满", "16:9", "4:3").forEach { label ->
                            Text(label, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                        }
                    }
                }
            }
        }

        // 1. 左侧遮罩上横向/纵向滑动误触：不得关闭抽屉
        composeRule.onNodeWithTag(PLAYER_SIDE_DRAWER_SCRIM_TAG).performTouchInput {
            swipeLeft()
        }
        composeRule.onNodeWithTag(PLAYER_SIDE_DRAWER_SCRIM_TAG).performTouchInput {
            swipeDown()
        }
        assertEquals(0, dismissCount)

        // 2. 从抽屉内部横向选项行起手，一路向左拖出抽屉边界进入左侧遮罩区再松手：不得关闭抽屉
        composeRule.onNodeWithTag("drawer_horizontal_chips").performTouchInput {
            down(center)
            moveBy(Offset(-600f, 0f))
            up()
        }
        assertEquals(0, dismissCount)

        // 3. 左侧遮罩单指轻点（非设置区常规关闭）：应正常关闭
        composeRule.onNodeWithTag(PLAYER_SIDE_DRAWER_SCRIM_TAG).performClick()
        assertEquals(1, dismissCount)
    }

    @Test
    fun fullscreenControls_rendersBottomLeftTransportAndDispatchesLockRotateSettings() {
        var settingsOpened = false
        var landscapeToggled = false
        var screenLocked = false
        var playPreviousCalled = false
        var playNextCalled = false
        var interactionCount = 0
        val fakePlayer = createMinimalFakePlayer(playWhenReady = true)
        val snapshot = PlayerPlaybackSnapshot(
            positionMs = 65_000L,
            bufferedMs = 120_000L,
            durationMs = 600_000L,
            playWhenReady = true,
            playbackState = Player.STATE_READY,
            isPlaying = true,
            seekable = true,
        )

        composeRule.setContent {
            MaterialTheme {
                PlayerFullscreenControls(
                    controller = fakePlayer,
                    snapshot = snapshot,
                    hasPreviousInQueue = true,
                    hasNextInQueue = true,
                    landscapeFullscreen = false,
                    rotationButtonContentDescription = "切换到横屏",
                    onLockScreen = { screenLocked = true },
                    onToggleLandscape = { landscapeToggled = true },
                    onOpenSettings = { settingsOpened = true },
                    onPlayPrevious = { playPreviousCalled = true },
                    onPlayNext = { playNextCalled = true },
                    onCancelPendingAutoNext = {},
                    onScrubPreviewChanged = {},
                    onUserInteraction = { interactionCount += 1 },
                )
            }
        }

        composeRule.onNodeWithTag(PLAYER_FULLSCREEN_BOTTOM_BAR_TAG).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("上一集").assertIsDisplayed().assertIsEnabled().performClick()
        composeRule.onNodeWithTag(PLAYER_FULLSCREEN_PLAY_PAUSE_TAG).assertIsDisplayed().performClick()
        composeRule.onNodeWithText("01:05").assertIsDisplayed()
        composeRule.onNodeWithText(" / 10:00").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("下一集").assertIsDisplayed().assertIsEnabled().performClick()
        composeRule.onNodeWithContentDescription("锁定操作和屏幕方向").assertIsDisplayed()
        composeRule.onNodeWithTag(PLAYER_LOCK_BUTTON_TAG).performClick()
        composeRule.onNodeWithContentDescription("切换到横屏").performClick()
        composeRule.onNodeWithContentDescription("播放设置").performClick()

        assertTrue(!fakePlayer.playWhenReady)
        assertTrue(playPreviousCalled)
        assertTrue(playNextCalled)
        assertTrue(screenLocked)
        assertTrue(landscapeToggled)
        assertTrue(settingsOpened)
        assertTrue(interactionCount >= 6)
    }

    @Test
    fun fullscreenControls_hideRotationAtEndAndInMultiWindowAndRestoreItForReplay() {
        val player = createMinimalFakePlayer(playWhenReady = false)
        val ended = mutableStateOf(true)
        val multiWindow = mutableStateOf(false)
        val locked = mutableStateOf(false)
        var rotations = 0
        composeRule.setContent {
            MaterialTheme {
                if (locked.value) {
                    PlayerScreenLockedOverlay(
                        onUnlock = { locked.value = false },
                        isInMultiWindowMode = multiWindow.value,
                    )
                } else {
                    PlayerFullscreenControls(
                        controller = player,
                        snapshot = PlayerPlaybackSnapshot(
                            positionMs = 0L, bufferedMs = 0L, durationMs = 60_000L,
                            playWhenReady = false, isPlaying = false, seekable = true,
                            playbackState = if (ended.value) Player.STATE_ENDED else Player.STATE_READY,
                        ),
                        hasPreviousInQueue = false,
                        hasNextInQueue = false,
                        landscapeFullscreen = false,
                        rotationButtonContentDescription = "切换到横屏",
                        isInMultiWindowMode = multiWindow.value,
                        onLockScreen = { locked.value = true },
                        onToggleLandscape = { rotations++ },
                        onOpenSettings = {},
                        onPlayPrevious = {},
                        onPlayNext = {},
                        onCancelPendingAutoNext = {},
                        onScrubPreviewChanged = {},
                        onUserInteraction = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(PLAYER_FULLSCREEN_PLAY_PAUSE_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(PLAYER_LOCK_BUTTON_TAG).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("切换到横屏").assertDoesNotExist()
        composeRule.runOnIdle {
            ended.value = false
            multiWindow.value = true
        }
        composeRule.onNodeWithContentDescription("切换到横屏").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("锁定操作").performClick()
        composeRule.onNodeWithContentDescription("解锁操作").performClick()
        composeRule.runOnIdle { multiWindow.value = false }
        composeRule.onNodeWithContentDescription("锁定操作和屏幕方向").assertIsDisplayed()
        assertEquals(0, rotations)
        composeRule.onNodeWithContentDescription("切换到横屏").performClick()
        assertEquals(1, rotations)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h780dp")
    fun fullscreenControls_keepsPreviousAndNextVisibleWhenDisabledEvenOnCompactPortraitWidth() {
        val fakePlayer = createMinimalFakePlayer(playWhenReady = true)
        val snapshot = PlayerPlaybackSnapshot(
            positionMs = 65_000L,
            bufferedMs = 120_000L,
            durationMs = 600_000L,
            playWhenReady = true,
            playbackState = Player.STATE_READY,
            isPlaying = true,
            seekable = true,
        )

        composeRule.setContent {
            MaterialTheme {
                PlayerFullscreenControls(
                    controller = fakePlayer,
                    snapshot = snapshot,
                    hasPreviousInQueue = false,
                    hasNextInQueue = false,
                    landscapeFullscreen = false,
                    rotationButtonContentDescription = "切换到横屏",
                    onLockScreen = {},
                    onToggleLandscape = {},
                    onOpenSettings = {},
                    onPlayPrevious = {},
                    onPlayNext = {},
                    onCancelPendingAutoNext = {},
                    onScrubPreviewChanged = {},
                    onUserInteraction = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("上一集").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag(PLAYER_FULLSCREEN_PLAY_PAUSE_TAG).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("下一集").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("播放设置").assertIsDisplayed()
    }

    @Test
    fun screenLockedOverlay_rendersUnlockButtonAndDispatchesUnlock() {
        var unlocked = false
        composeRule.setContent {
            MaterialTheme {
                PlayerScreenLockedOverlay(onUnlock = { unlocked = true })
            }
        }

        composeRule.onNodeWithContentDescription("解锁操作和屏幕方向").assertIsDisplayed()
        composeRule.onNodeWithTag(PLAYER_UNLOCK_BUTTON_TAG).assertIsDisplayed().performClick()
        assertTrue(unlocked)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun sideDrawer_allowsIncrementalVerticalAndHorizontalScrollAndBlocksUnderlyingTouches() {
        var underlyingTaps = 0
        lateinit var vScroll: ScrollState
        lateinit var hScroll: ScrollState

        composeRule.setContent {
            MaterialTheme {
                vScroll = rememberScrollState()
                hScroll = rememberScrollState()
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable { underlyingTaps += 1 },
                    )
                    PlayerOptionSheet(
                        title = "播放设置",
                        subtitle = "速度 / 画面比例 / 音频 / 自动连播",
                        onDismiss = {},
                        presentation = PlayerOptionSheetPresentation.SideDrawer,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(vScroll)
                                .testTag("drawer_vertical_scroll"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(hScroll)
                                    .testTag("drawer_horizontal_scroll"),
                            ) {
                                listOf("0.5x", "0.75x", "正常", "1.25x", "1.5x", "1.75x", "2x").forEach { label ->
                                    Text(label, modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp))
                                }
                            }
                            repeat(12) { index ->
                                Text(
                                    text = "设置项 $index",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .padding(horizontal = 16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 模拟真机 120Hz 逐帧小步长拖动手势（每帧位移小于 touchSlop）：纵/横向均必须顺畅滚动
        composeRule.onNodeWithTag("drawer_vertical_scroll").performTouchInput {
            down(center)
            repeat(20) {
                moveBy(Offset(0f, -12f))
                advanceEventTime(8L)
            }
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Expected verticalScroll to advance, was ${vScroll.value}", vScroll.value > 0)

        composeRule.onNodeWithTag("drawer_vertical_scroll").performTouchInput {
            down(center)
            repeat(20) {
                moveBy(Offset(0f, 12f))
                advanceEventTime(8L)
            }
            up()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("drawer_horizontal_scroll").performTouchInput {
            down(center)
            repeat(20) {
                moveBy(Offset(-12f, 0f))
                advanceEventTime(8L)
            }
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Expected horizontalScroll to advance, was ${hScroll.value}", hScroll.value > 0)

        // 点击抽屉空白区仍不得穿透到底层播放器表面
        composeRule.onNodeWithTag(PLAYER_SIDE_DRAWER_TAG).performClick()
        assertEquals(0, underlyingTaps)
    }

    @Test
    fun fullscreenControls_playButtonRecoversIdleEmptyPlayer() {
        var recoverCount = 0
        val idlePlayer = createMinimalFakePlayer(
            playWhenReady = false,
            playbackState = Player.STATE_IDLE,
        )
        val snapshot = PlayerPlaybackSnapshot(
            positionMs = 0L,
            bufferedMs = 0L,
            durationMs = 0L,
            playWhenReady = false,
            playbackState = Player.STATE_IDLE,
            isPlaying = false,
            seekable = false,
        )

        composeRule.setContent {
            MaterialTheme {
                PlayerFullscreenControls(
                    controller = idlePlayer,
                    snapshot = snapshot,
                    hasPreviousInQueue = false,
                    hasNextInQueue = false,
                    landscapeFullscreen = false,
                    rotationButtonContentDescription = "进入横屏",
                    onLockScreen = {},
                    onToggleLandscape = {},
                    onOpenSettings = {},
                    onPlayPrevious = {},
                    onPlayNext = {},
                    onCancelPendingAutoNext = {},
                    onScrubPreviewChanged = {},
                    onUserInteraction = {},
                    onRecoverPlayback = { recoverCount += 1 },
                )
            }
        }

        composeRule.onNodeWithTag(PLAYER_FULLSCREEN_PLAY_PAUSE_TAG).performClick()
        assertEquals(1, recoverCount)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w840dp-h360dp")
    fun tabletopControls_recoversIdlePlayerAndSupportsEmbeddedSettingsScrollAndExitSplit() {
        var recoverCount = 0
        var exitSplitCount = 0
        val activeSheet = androidx.compose.runtime.mutableStateOf<PlayerSheet?>(null)
        val idlePlayer = createMinimalFakePlayer(
            playWhenReady = false,
            playbackState = Player.STATE_IDLE,
            volume = 0.6f,
        )
        val snapshot = PlayerPlaybackSnapshot(
            positionMs = 120_000L,
            bufferedMs = 180_000L,
            durationMs = 600_000L,
            playWhenReady = false,
            playbackState = Player.STATE_IDLE,
            isPlaying = false,
            seekable = true,
        )
        val uiState = PlayerUiState(
            isLoading = false,
            currentItemId = "ep-1",
            currentItemName = "第一集",
            currentItemSubtitle = "测试剧集 · S1E1",
        )

        composeRule.setContent {
            MaterialTheme {
                PlayerTabletopControls(
                    controller = idlePlayer,
                    snapshot = snapshot,
                    uiState = uiState,
                    currentTracks = null,
                    chapterTimesMs = emptyList(),
                    activeSheet = activeSheet.value,
                    activeSkipAction = null,
                    hasPreviousInQueue = false,
                    hasNextInQueue = false,
                    onFinish = {},
                    onExitTabletopToFullscreen = { exitSplitCount += 1 },
                    onSkipAction = {},
                    onDismissPlaylistNotice = {},
                    onRetryError = {},
                    onShowErrorDetail = {},
                    onOpenSheet = { activeSheet.value = it },
                    onDismissSheet = { activeSheet.value = null },
                    onPickItem = {},
                    onPlayPrevious = {},
                    onPlayNext = {},
                    onSelectAudioTrack = {},
                    onSelectSubtitleTrack = {},
                    onAutoPlayNextChanged = {},
                    onDisplayAspectModeChanged = {},
                    onDanmakuEnabledChanged = {},
                    onDanmakuPreview = {},
                    onDanmakuCommit = {},
                    onDanmakuAddKeyword = {},
                    onDanmakuRemoveKeyword = {},
                    onCancelPendingAutoNext = {},
                    onScrubPreviewChanged = {},
                    onRecoverPlayback = { recoverCount += 1 },
                )
            }
        }

        // 1. 悬停主控制台：标题、恢复播放键与退出悬停全屏键可用
        composeRule.onNodeWithText("第一集").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("播放").assertIsDisplayed().performClick()
        assertEquals(1, recoverCount)
        composeRule.onNodeWithContentDescription("切回全屏").assertIsDisplayed().performClick()
        assertEquals(1, exitSplitCount)

        // 2. 点击「播放设置」在下半屏内嵌展开，验证内容展示与关闭返回主控制台
        composeRule.onNodeWithText("播放设置").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("速度 / 画面比例 / 音频 / 自动连播").assertIsDisplayed()
        composeRule.onNodeWithText("播放速度").assertIsDisplayed()
        composeRule.onNodeWithText("静音").performScrollTo().assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(0f, idlePlayer.volume, 0f) }
        composeRule.onNodeWithText("取消静音").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("关闭").performClick()
        composeRule.onNodeWithText("播放设置").performClick()
        composeRule.onNodeWithText("取消静音").performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(0.6f, idlePlayer.volume, 0f) }
        composeRule.onNodeWithText("静音").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("关闭").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("第一集").assertIsDisplayed()
    }

    @Test
    fun muteButtonDisablesWithoutVolumeControlAndRecoversOnReconnect() {
        var volumeCommandAvailable = true
        val listeners = mutableSetOf<Player.Listener>()
        val player = createMinimalFakePlayer(
            playWhenReady = true,
            volumeCommandAvailable = { volumeCommandAvailable },
            listeners = listeners,
        )
        val controller = androidx.compose.runtime.mutableStateOf<Player?>(player)
        composeRule.setContent {
            MaterialTheme {
                PlayerOptionSheetLayer(
                    sheet = PlayerSheet.Settings,
                    uiState = PlayerUiState(),
                    tracks = null,
                    player = controller.value,
                    chapterTimesMs = emptyList(),
                    onDismiss = {},
                    onPickItem = {},
                    onSelectAudioTrack = {},
                    onSelectSubtitleTrack = {},
                    onAutoPlayNextChanged = {},
                    onDisplayAspectModeChanged = {},
                    onDanmakuEnabledChanged = {},
                    onDanmakuPreview = {},
                    onDanmakuCommit = {},
                    onDanmakuAddKeyword = {},
                    onDanmakuRemoveKeyword = {},
                    presentation = PlayerOptionSheetPresentation.SideDrawer,
                )
            }
        }

        val muteButton = composeRule.onNodeWithText("静音").performScrollTo().assertIsEnabled()
        composeRule.runOnIdle {
            volumeCommandAvailable = false
            listeners.forEach { it.onAvailableCommandsChanged(Player.Commands.EMPTY) }
        }
        muteButton.assertIsNotEnabled()
        composeRule.runOnIdle {
            volumeCommandAvailable = true
            val commands = Player.Commands.Builder().add(Player.COMMAND_SET_VOLUME).build()
            listeners.forEach { it.onAvailableCommandsChanged(commands) }
        }
        muteButton.assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(0f, player.volume, 0f)
            controller.value = null
        }
        muteButton.assertIsNotEnabled()
        composeRule.runOnIdle { controller.value = player }
        composeRule.onNodeWithText("取消静音").assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(1f, player.volume, 0f) }
    }

    private fun createMinimalFakePlayer(
        playWhenReady: Boolean,
        playbackState: Int = Player.STATE_READY,
        volume: Float = 1f,
        volumeCommandAvailable: () -> Boolean = { true },
        listeners: MutableSet<Player.Listener> = mutableSetOf(),
    ): Player {
        var currentPlayWhenReady = playWhenReady
        var currentVolume = volume
        return java.lang.reflect.Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getPlayWhenReady" -> currentPlayWhenReady
                "setPlayWhenReady" -> {
                    currentPlayWhenReady = args?.firstOrNull() as? Boolean ?: false
                    Unit
                }
                "getPlaybackState" -> playbackState
                "getCurrentPosition" -> 65_000L
                "getDuration" -> 600_000L
                "getVolume" -> currentVolume
                "mute", "unmute" -> {
                    currentVolume = if (method.name == "mute") 0f else volume
                    listeners.forEach { it.onVolumeChanged(currentVolume) }
                    Unit
                }
                "addListener" -> {
                    listeners.add(requireNotNull(args)[0] as Player.Listener)
                    Unit
                }
                "removeListener" -> {
                    listeners.remove(requireNotNull(args)[0] as Player.Listener)
                    Unit
                }
                "isCurrentMediaItemSeekable" -> true
                "isCommandAvailable" -> args?.firstOrNull() != Player.COMMAND_SET_VOLUME || volumeCommandAvailable()
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    else -> null
                }
            }
        } as Player
    }
}
