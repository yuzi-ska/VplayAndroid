/*
 * 创建时间：2026-09-08 12:00:00
 *
 * 播放器顶栏：返回 + 当前媒体信息 + 播放列表/音轨/字幕入口。
 *
 * 从 PlayerScreen 整块迁出以控制其体量；标题槽展示当前播放条目
 * （集名 + 剧集名 · S#E#，电影只显示片名），信息由 PlayerViewModel 经种子或轻量查询解析。
 */

package com.vplay.android.ui.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Comment
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.media3.common.C
import androidx.media3.common.Tracks
import com.vplay.android.BuildConfig
import com.vplay.android.R
import com.vplay.android.domain.model.BaseItem

/** 顶栏可打开的选项面板；面板本体（BottomSheet）仍由 PlayerScreen 承载 */
internal enum class PlayerSheet {
    Playlist,
    Audio,
    Subtitle,
    Chapters,
    /** 弹幕：开关与样式（字号/密度/透明度/速度/显示区域/屏蔽词），支持播放中动态调整 */
    Danmaku,
    /** 播放设置：由 Media3 控制栏内置的 ⚙ 按钮接管打开（见 PlayerScreen），不在顶栏新增图标 */
    Settings,
}

/**
 * 季集号标签：`S2E5`，与详情页元信息与集列表的 `S#E#`（无空格、不补零）风格一致。
 * 只有季号或只有集号时各自降级展示；两者都缺返回 null，调用方不渲染占位文本。
 */
internal fun episodeCodeLabel(item: BaseItem): String? {
    val season = item.parentIndexNumber?.let { "S$it" }
    val episode = item.indexNumber?.let { "E$it" }
    return listOfNotNull(season, episode).joinToString("").takeIf { it.isNotEmpty() }
}

/**
 * 播放中：点一下才出顶栏（半透明）；片尾：固定出顶栏方便返回。
 * showTopBar 的判定留在 PlayerScreen（依赖控制器可见性回调），这里只负责渲染。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerTopBar(
    uiState: PlayerUiState,
    currentTracks: Tracks?,
    chapterCount: Int,
    onFinish: () -> Unit,
    onSheetSelected: (PlayerSheet) -> Unit,
    modifier: Modifier = Modifier,
    playbackEnded: Boolean = false,
    showRestoreTabletopAction: Boolean = false,
    onRestoreTabletop: () -> Unit = {},
    debugSimulatedTabletop: Boolean = false,
    onToggleDebugSimulatedTabletop: (() -> Unit)? = null,
) {
    val audioOptionCount = countTrackOptions(currentTracks, C.TRACK_TYPE_AUDIO)
    val subtitleOptionCount = countTrackOptions(currentTracks, C.TRACK_TYPE_TEXT)
    // 沉浸播放态只按 displayCutout 避让顶部物理挖孔（竖屏避孔、横屏为 0），不订阅 statusBars：
    // Android/OEM 在按键旋转后会泄露竖屏 statusBars 高度，导致横屏顶栏整体向下偏移；
    // 片尾显式恢复系统栏时再合并 statusBars。
    val topBarInsets = (
        if (playbackEnded) {
            WindowInsets.statusBars.union(WindowInsets.displayCutout)
        } else {
            WindowInsets.displayCutout
        }
    ).only(WindowInsetsSides.Top)
    TopAppBar(
        title = {
            // 当前条目为空串时不渲染，顶栏不出现空标题占位
            Column(modifier = Modifier.fillMaxWidth()) {
                if (uiState.currentItemName.isNotEmpty()) {
                    Text(
                        text = uiState.currentItemName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (uiState.currentItemSubtitle.isNotEmpty()) {
                    Text(
                        text = uiState.currentItemSubtitle,
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onFinish) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                )
            }
        },
        actions = {
            if (showRestoreTabletopAction) {
                IconButton(onClick = onRestoreTabletop) {
                    Icon(
                        imageVector = Icons.Filled.Splitscreen,
                        contentDescription = stringResource(R.string.player_tabletop_enter_split),
                        tint = Color.White,
                    )
                }
            }
            // 仅 Debug 构建可见的悬停模拟开关：供直板机实机验收下半屏控制台，Release 经 R8 常量折叠彻底剔除
            if (BuildConfig.DEBUG && onToggleDebugSimulatedTabletop != null && !showRestoreTabletopAction) {
                IconButton(onClick = onToggleDebugSimulatedTabletop) {
                    Icon(
                        imageVector = Icons.Filled.Splitscreen,
                        contentDescription = "模拟悬停分屏",
                        tint = if (debugSimulatedTabletop) Color(0xFF7DD3FC) else Color.White.copy(alpha = 0.7f),
                    )
                }
            }
            if (chapterCount > 0) {
                IconButton(onClick = { onSheetSelected(PlayerSheet.Chapters) }) {
                    Icon(Icons.Filled.Bookmarks, contentDescription = stringResource(R.string.player_chapters), tint = Color.White)
                }
            }
            // 随机队列（整个媒体库范围）与季集播放列表（当前季）各自独立，
            // 队列存在时优先展示随机队列
            if ((uiState.randomQueueItemIds?.size ?: 0) > 1 ||
                (uiState.playlistSeed?.episodes?.size ?: 0) > 1
            ) {
                IconButton(onClick = { onSheetSelected(PlayerSheet.Playlist) }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = "播放列表",
                        tint = Color.White,
                    )
                }
            }
            if (audioOptionCount >= 2) {
                IconButton(onClick = { onSheetSelected(PlayerSheet.Audio) }) {
                    Icon(
                        imageVector = Icons.Filled.Audiotrack,
                        contentDescription = "音轨",
                        tint = Color.White,
                    )
                }
            }
            if (subtitleOptionCount >= 1) {
                IconButton(onClick = { onSheetSelected(PlayerSheet.Subtitle) }) {
                    Icon(
                        imageVector = Icons.Filled.Subtitles,
                        contentDescription = "字幕",
                        tint = Color.White,
                    )
                }
            }
            // 常显：未配置弹幕服务时也让用户进面板看到原因，比隐藏更好排障
            IconButton(onClick = { onSheetSelected(PlayerSheet.Danmaku) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Comment,
                    contentDescription = stringResource(R.string.danmaku_title),
                    tint = if (uiState.danmakuPreferences.enabled) {
                        Color.White
                    } else {
                        Color.White.copy(alpha = 0.4f)
                    },
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Black.copy(alpha = 0.3f),
            navigationIconContentColor = Color.White,
            actionIconContentColor = Color.White,
        ),
        windowInsets = topBarInsets,
        modifier = modifier.fillMaxWidth(),
    )
}
