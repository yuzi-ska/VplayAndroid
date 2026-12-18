/*
 * 创建时间：2026-09-19 12:10:00
 *
 * 播放器弹层：播放列表 / 随机队列 / 音轨 / 字幕 / 播放设置的面板分发，以及共用的深色底部面板与
 * 行、胶囊、开关样式。
 *
 * 从 PlayerScreen 拆出的原因：这一组只负责"面板长什么样、点一行回调什么"，与播放器主屏的状态机、
 * 手势、PiP、系统栏没有共同变化理由；统一面板样式集中在这里，避免 Dropdown 与 Sheet 两套写法。
 */

package com.vplay.android.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.DisplayAspectMode
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.PlaybackPlaylistSeed
import com.vplay.android.R
import com.vplay.android.ui.components.LARGE_SCREEN_WIDTH_DP
import com.vplay.android.ui.components.currentWindowWidthDp

/**
 * 播放器选项面板的三种展示形态：
 * - [BottomSheet]：竖屏手机，传统底部弹出面板；
 * - [SideDrawer]：横屏手机 / 折叠屏展开态 / 平板，贴右半透明抽屉，不压底部字幕且保留左侧大块实时画面；
 * - [Embedded]：折叠屏悬停态（Tabletop），直接内嵌于下半屏控制台。
 */
internal enum class PlayerOptionSheetPresentation {
    BottomSheet,
    SideDrawer,
    Embedded,
}

private val PlayerSideDrawerBackground = Color(0xDC101114)
private val PlayerSideDrawerScrim = Color(0x3D000000)

internal const val PLAYER_SIDE_DRAWER_TAG = "player_side_drawer"
internal const val PLAYER_SIDE_DRAWER_SCRIM_TAG = "player_side_drawer_scrim"

internal fun resolvePlayerOptionSheetPresentation(
    isTabletopMode: Boolean,
    windowWidthDp: Int,
    windowHeightDp: Int,
): PlayerOptionSheetPresentation = when {
    isTabletopMode -> PlayerOptionSheetPresentation.Embedded
    windowWidthDp >= LARGE_SCREEN_WIDTH_DP -> PlayerOptionSheetPresentation.SideDrawer
    windowWidthDp > windowHeightDp && windowWidthDp >= 500 -> PlayerOptionSheetPresentation.SideDrawer
    else -> PlayerOptionSheetPresentation.BottomSheet
}

/** 宽屏右侧抽屉宽度（dp）：上限不超过屏宽 42%，钳位在 280..360dp，确保左侧留足画面与字幕空间。 */
internal fun resolveSideDrawerWidthDp(windowWidthDp: Int): Int {
    if (windowWidthDp <= 0) return 320
    return (windowWidthDp * 0.42f).toInt().coerceIn(280, 360)
}

/**
 * 当前应弹哪个面板，以及面板内容装配。
 *
 * 面板负责渲染选项，转发切集和选轨请求，通过播放器控制速度与静音。
 * 这里只在「没有可展示内容」时调用 onDismiss 关面板（如播放列表种子丢失、音轨为空）。
 */
@Composable
internal fun PlayerOptionSheetLayer(
    sheet: PlayerSheet?,
    uiState: PlayerUiState,
    tracks: Tracks?,
    player: Player?,
    chapterTimesMs: List<Long>,
    onDismiss: () -> Unit,
    onPickItem: (BaseItem) -> Unit,
    onSelectAudioTrack: (PlayerTrackOption) -> Unit,
    onSelectSubtitleTrack: (PlayerTrackOption) -> Unit,
    onAutoPlayNextChanged: (Boolean) -> Unit,
    onDisplayAspectModeChanged: (DisplayAspectMode) -> Unit,
    onDanmakuEnabledChanged: (Boolean) -> Unit,
    onDanmakuPreview: (DanmakuPreferences) -> Unit,
    onDanmakuCommit: () -> Unit,
    onDanmakuAddKeyword: (String) -> Unit,
    onDanmakuRemoveKeyword: (String) -> Unit,
    modifier: Modifier = Modifier,
    presentation: PlayerOptionSheetPresentation = PlayerOptionSheetPresentation.BottomSheet,
) {
    when (sheet) {
        PlayerSheet.Chapters -> {
            val current = chapterTimesMs.indexOfLast { it <= (player?.currentPosition ?: 0) }
            PlayerOptionSheet(
                title = stringResource(R.string.player_chapters),
                subtitle = pluralStringResource(R.plurals.player_chapter_count, chapterTimesMs.size, chapterTimesMs.size),
                onDismiss = onDismiss,
                presentation = presentation,
                modifier = modifier,
            ) {
                LazyColumn(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    itemsIndexed(chapterTimesMs) { index, timeMs ->
                        PlayerOptionRow(leading = null, title = stringResource(R.string.player_chapter_number, index + 1),
                            subtitle = android.text.format.DateUtils.formatElapsedTime(timeMs / 1000), selected = index == current,
                            enabled = true, onClick = { player?.seekTo(timeMs); onDismiss() })
                    }
                }
            }
        }
        PlayerSheet.Playlist -> {
            val queueItemIds = uiState.randomQueueItemIds
            if (queueItemIds != null && queueItemIds.isNotEmpty()) {
                PlayerOptionSheet(
                    title = "随机播放队列",
                    subtitle = "共 ${queueItemIds.size} 项",
                    onDismiss = onDismiss,
                    presentation = presentation,
                    modifier = modifier,
                ) {
                    RandomPlaybackQueueList(
                        queueItemIds = queueItemIds,
                        currentItemId = uiState.currentItemId,
                        onItemClick = { itemId ->
                            onDismiss()
                            onPickItem(BaseItem(id = itemId, name = "", type = ""))
                        },
                    )
                }
            } else {
                uiState.playlistSeed?.let { seed ->
                    PlayerOptionSheet(
                        title = "播放列表",
                        subtitle = "共 ${seed.episodes.size} 集",
                        onDismiss = onDismiss,
                        presentation = presentation,
                        modifier = modifier,
                    ) {
                        PlaybackPlaylistList(
                            seed = seed,
                            currentItemId = uiState.currentItemId,
                            onEpisodeClick = { episode ->
                                onDismiss()
                                onPickItem(episode)
                            },
                        )
                    }
                } ?: run { onDismiss() }
            }
        }
        PlayerSheet.Audio -> {
            val options = buildAudioTrackOptions(tracks)
            if (options.isEmpty()) {
                onDismiss()
            } else {
                PlayerOptionSheet(
                    title = "音轨",
                    subtitle = "共 ${options.size} 条",
                    onDismiss = onDismiss,
                    presentation = presentation,
                    modifier = modifier,
                ) {
                    PlayerTrackOptionList(
                        options = options,
                        onSelect = { option ->
                            onDismiss()
                            onSelectAudioTrack(option)
                        },
                    )
                }
            }
        }
        PlayerSheet.Subtitle -> {
            val options = buildSubtitleTrackOptions(tracks)
            PlayerOptionSheet(
                title = "字幕",
                subtitle = if (options.isEmpty()) "无可选字幕" else "共 ${options.size} 条",
                onDismiss = onDismiss,
                presentation = presentation,
                modifier = modifier,
            ) {
                PlayerTrackOptionList(
                    options = listOf(
                        PlayerTrackOption(
                            id = SUBTITLE_TRACK_OFF_ID,
                            title = "关闭字幕",
                            selected = !isSubtitleEnabled(tracks),
                        ),
                    ) + options,
                    onSelect = { option ->
                        onDismiss()
                        onSelectSubtitleTrack(option)
                    },
                )
            }
        }
        PlayerSheet.Settings -> {
            PlayerOptionSheet(
                title = "播放设置",
                subtitle = "速度 / 画面比例 / 音频 / 自动连播",
                onDismiss = onDismiss,
                presentation = presentation,
                modifier = modifier,
            ) {
                // 横屏下弹层可视高度只有屏高一小段：内容必须有滚动容器才够得到底部开关，标题行固定。
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    PlayerSettingsSection("播放速度")
                    var speed by remember { mutableStateOf(player?.playbackParameters?.speed ?: 1f) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { rate ->
                            PlayerChoiceChip(
                                label = if (rate == 1f) "正常" else "${rate}x",
                                selected = speed == rate,
                            ) {
                                speed = rate
                                player?.setPlaybackSpeed(rate)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    PlayerSettingsSection("画面比例")
                    // 顺序对齐主流流媒体播放器：先动态适配（自适应/拉伸/裁剪），再固定比例窗口
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            DisplayAspectMode.FIT to "自适应",
                            DisplayAspectMode.STRETCH to "拉伸",
                            DisplayAspectMode.CROP to "裁剪铺满",
                            DisplayAspectMode.RATIO_16_9 to "16:9",
                            DisplayAspectMode.RATIO_4_3 to "4:3",
                        ).forEach { (mode, label) ->
                            PlayerChoiceChip(
                                label = label,
                                selected = uiState.displayAspectMode == mode,
                            ) {
                                onDisplayAspectModeChanged(mode)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    PlayerSettingsSection("音频")
                    var audioMuted by remember(player) { mutableStateOf(player?.volume == 0f) }
                    var canToggleMute by remember(player) {
                        mutableStateOf(player?.isCommandAvailable(Player.COMMAND_SET_VOLUME) == true)
                    }
                    DisposableEffect(player) {
                        val listener = object : Player.Listener {
                            override fun onVolumeChanged(volume: Float) {
                                audioMuted = volume == 0f
                            }

                            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                                canToggleMute = availableCommands.contains(Player.COMMAND_SET_VOLUME)
                            }
                        }
                        player?.addListener(listener)
                        onDispose { player?.removeListener(listener) }
                    }
                    Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                        PlayerChoiceChip(
                            label = if (audioMuted) "取消静音" else "静音",
                            selected = audioMuted,
                            enabled = canToggleMute,
                        ) {
                            if (audioMuted) player?.unmute() else player?.mute()
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    PlayerSettingSwitchRow(
                        title = "自动下一集",
                        subtitle = "一集播完自动继续下一集；季末自动进入下一季第一集，随机播放按队尾停止",
                        checked = uiState.autoPlayNextEnabled,
                        onCheckedChange = onAutoPlayNextChanged,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
        PlayerSheet.Danmaku -> {
            PlayerDanmakuSheet(
                state = uiState.danmaku,
                preferences = uiState.danmakuPreferences,
                onDismiss = onDismiss,
                onEnabledChanged = onDanmakuEnabledChanged,
                onPreview = onDanmakuPreview,
                onCommit = onDanmakuCommit,
                onAddKeyword = onDanmakuAddKeyword,
                onRemoveKeyword = onDanmakuRemoveKeyword,
                presentation = presentation,
                modifier = modifier,
            )
        }
        null -> Unit
    }
}

/**
 * 统一深色选项面板：
 * - [PlayerOptionSheetPresentation.BottomSheet]：竖屏手机底部弹窗；
 * - [PlayerOptionSheetPresentation.SideDrawer]：横屏/展开大屏贴右半透明抽屉（不压底部字幕、零重动画保 120Hz）；
 * - [PlayerOptionSheetPresentation.Embedded]：折叠屏悬停态内嵌下半屏控制台。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerOptionSheet(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    presentation: PlayerOptionSheetPresentation = PlayerOptionSheetPresentation.BottomSheet,
    content: @Composable () -> Unit,
) {
    when (presentation) {
        PlayerOptionSheetPresentation.Embedded -> {
            Surface(
                color = PlayerOverlayBackground,
                contentColor = Color.White,
                modifier = modifier.fillMaxSize(),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    PlayerOptionSheetHeader(title = title, subtitle = subtitle, onDismiss = onDismiss)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        content()
                    }
                }
            }
        }

        PlayerOptionSheetPresentation.SideDrawer -> {
            BackHandler(onBack = onDismiss)
            val currentOnDismiss by rememberUpdatedState(onDismiss)
            val drawerWidthDp = resolveSideDrawerWidthDp(currentWindowWidthDp())
            // 抽屉贴窗口的 End 边，对侧的导航栏和挖孔不占用面板内容宽度。
            val drawerInsets = WindowInsets.navigationBars
                .union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.End + WindowInsetsSides.Vertical)
            Row(modifier = modifier.fillMaxSize()) {
                // 左侧点击遮罩：仅占抽屉左侧可视区域，严格区分「单指轻点」与「滑动误触」——
                // 位移超过 touchSlop、滑出遮罩边界或多指触控均视为滑动误触不关闭，同时消费事件防穿透到视频层。
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(PlayerSideDrawerScrim)
                        .testTag(PLAYER_SIDE_DRAWER_SCRIM_TAG)
                        .semantics {
                            onClick(label = "关闭") {
                                currentOnDismiss()
                                true
                            }
                        }
                        .pointerInput(Unit) {
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                val downPosition = down.position
                                var movedBeyondSlop = false
                                var canceled = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val changes = event.changes
                                    if (changes.size > 1) {
                                        movedBeyondSlop = true
                                    }
                                    val primary = changes.firstOrNull { it.id == down.id }
                                    if (primary == null) {
                                        canceled = true
                                        break
                                    }
                                    if ((primary.position - downPosition).getDistance() > touchSlop) {
                                        movedBeyondSlop = true
                                    }
                                    if (primary.isOutOfBounds(size, extendedTouchPadding)) {
                                        canceled = true
                                    }
                                    val isUp = primary.changedToUpIgnoreConsumed()
                                    changes.forEach { it.consume() }
                                    if (isUp) {
                                        if (!movedBeyondSlop && !canceled) {
                                            currentOnDismiss()
                                        }
                                        break
                                    }
                                    if (!primary.pressed) {
                                        break
                                    }
                                }
                            }
                        },
                )
                // 右侧半透明抽屉：占右缘 280..360dp，左侧留足实时画面与底部字幕；
                // 仅挂占位 pointerInput 阻断命中测试向底层 PlayerVideoSurface 穿透，严禁在 Main 阶段主动 consume，
                // 否则会破坏子级 verticalScroll/horizontalScroll/LazyColumn 在 Final 阶段的 touchSlop 判定。
                Surface(
                    color = PlayerSideDrawerBackground,
                    contentColor = Color.White,
                    modifier = Modifier
                        .width(drawerWidthDp.dp)
                        .fillMaxHeight()
                        .testTag(PLAYER_SIDE_DRAWER_TAG)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Main)
                                }
                            }
                        },
                ) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        VerticalDivider(
                            thickness = 1.dp,
                            color = Color.White.copy(alpha = 0.12f),
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .windowInsetsPadding(drawerInsets),
                        ) {
                            PlayerOptionSheetHeader(title = title, subtitle = subtitle, onDismiss = onDismiss)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            ) {
                                content()
                            }
                        }
                    }
                }
            }
        }

        PlayerOptionSheetPresentation.BottomSheet -> {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onDismiss,
                sheetState = sheetState,
                containerColor = PlayerOverlayBackground,
                contentColor = Color.White,
                dragHandle = null,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp),
                ) {
                    PlayerOptionSheetHeader(title = title, subtitle = subtitle, onDismiss = onDismiss)
                    content()
                    Spacer(modifier = Modifier.padding(bottom = 12.dp))
                }
            }
        }
    }
}

@Composable
private fun PlayerOptionSheetHeader(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.65f),
                )
            }
        }
        IconButton(onClick = onDismiss) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "关闭",
                tint = Color.White,
            )
        }
    }
}

@Composable
internal fun PlaybackPlaylistList(
    seed: PlaybackPlaylistSeed,
    currentItemId: String,
    onEpisodeClick: (BaseItem) -> Unit,
) {
    // 用 index 作副标题，避免 items 里 indexOf 导致每次重组跳动
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = seed.episodes
            .indexOfFirst { it.id == currentItemId }
            .coerceAtLeast(0),
    )
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        itemsIndexed(
            items = seed.episodes,
            key = { _, episode -> episode.id },
        ) { index, episode ->
            val selected = episode.id == currentItemId
            PlayerOptionRow(
                leading = formatPlaylistEpisodeNumber(episode),
                title = episode.name,
                subtitle = "${index + 1}/${seed.episodes.size}",
                selected = selected,
                enabled = !selected,
                onClick = { onEpisodeClick(episode) },
            )
        }
    }
}

/**
 * 随机播放队列弹层：媒体库"随机播放"进入时展示整个队列。
 * 队列只保存 ID，未逐个拉取元数据，标题退化为"第 N 项"；
 * 点击任意项通过 switchTo 切到该项（播放器侧会按完整条目重新拉取）。
 */
@Composable
internal fun RandomPlaybackQueueList(
    queueItemIds: List<String>,
    currentItemId: String,
    onItemClick: (String) -> Unit,
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = queueItemIds
            .indexOfFirst { it == currentItemId }
            .coerceAtLeast(0),
    )
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        itemsIndexed(
            items = queueItemIds,
            key = { _, itemId -> itemId },
        ) { index, itemId ->
            val selected = itemId == currentItemId
            PlayerOptionRow(
                leading = null,
                title = if (selected) "当前播放" else "第 ${index + 1} 项",
                subtitle = "${index + 1}/${queueItemIds.size}",
                selected = selected,
                enabled = !selected,
                onClick = { onItemClick(itemId) },
            )
        }
    }
}

@Composable
internal fun PlayerTrackOptionList(
    options: List<PlayerTrackOption>,
    onSelect: (PlayerTrackOption) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        itemsIndexed(
            items = options,
            key = { _, option -> option.id },
        ) { _, option ->
            PlayerOptionRow(
                leading = null,
                title = option.title,
                subtitle = option.subtitle,
                selected = option.selected,
                enabled = true,
                onClick = { onSelect(option) },
            )
        }
    }
}

@Composable
private fun PlayerOptionRow(
    leading: String?,
    title: String,
    subtitle: String?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clickable(enabled = enabled, onClick = onClick),
        color = if (selected) {
            Color.White.copy(alpha = 0.14f)
        } else {
            Color.Transparent
        },
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                Text(
                    text = leading,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) Color.White else Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** 播放设置面板里的小节标题 */
@Composable
internal fun PlayerSettingsSection(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = Color.White.copy(alpha = 0.65f),
        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
    )
}

/** 播放设置面板里的胶囊选项（速度/音频）：选中高亮 */
@Composable
internal fun PlayerChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val textAlpha = when {
        !enabled -> 0.38f
        selected -> 1f
        else -> 0.7f
    }
    Surface(
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
        color = Color.White.copy(alpha = if (enabled && selected) 0.22f else 0.08f),
        shape = RoundedCornerShape(20.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = textAlpha),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

/** 播放设置面板里的开关行：标题 + 副标题 + 右侧 Switch，沿用深色面板白字样式 */
@Composable
internal fun PlayerSettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.65f),
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

private fun formatPlaylistEpisodeNumber(item: BaseItem): String =
    episodeCodeLabel(item) ?: "集"
