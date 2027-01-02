package com.vplay.android.ui.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplay.android.R
import com.vplay.android.data.settings.DanmakuChange
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.ui.components.DanmakuControls

@Composable
internal fun PlayerDanmakuSheet(
    state: DanmakuUiState,
    preferences: DanmakuPreferences,
    onDismiss: () -> Unit,
    onEnabledChanged: (Boolean) -> Unit,
    onPreview: (DanmakuChange) -> Unit,
    onCommit: () -> Unit,
    onAddKeyword: (String) -> Unit,
    onRemoveKeyword: (String) -> Unit,
    modifier: Modifier = Modifier,
    presentation: PlayerOptionSheetPresentation = PlayerOptionSheetPresentation.BottomSheet,
) {
    PlayerOptionSheet(
        title = stringResource(R.string.danmaku_title),
        subtitle = danmakuStatusText(state),
        onDismiss = onDismiss,
        presentation = presentation,
        modifier = modifier,
    ) {
        // 内容高于可视区时必须可滚动：横屏下弹层可视高度只有屏高一小段，
        // 没有滚动则下半部分（屏蔽词等）永远够不到。标题行在 PlayerOptionSheet 里固定。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            DanmakuStateDetailRow(state)

            PlayerSettingSwitchRow(
                title = stringResource(R.string.danmaku_enabled),
                subtitle = stringResource(R.string.danmaku_settings_hint),
                checked = preferences.enabled,
                onCheckedChange = onEnabledChanged,
            )
            Spacer(modifier = Modifier.height(8.dp))

            val white = Color.White
            MaterialTheme(
                colorScheme = MaterialTheme.colorScheme.copy(
                    primary = white,
                    onSurface = white,
                    onSurfaceVariant = white.copy(alpha = 0.7f),
                    secondaryContainer = white.copy(alpha = 0.3f),
                    outline = white.copy(alpha = 0.4f),
                ),
            ) {
                DanmakuControls(
                    preferences = preferences,
                    onPreview = onPreview,
                    onCommit = onCommit,
                    onAddKeyword = onAddKeyword,
                    onRemoveKeyword = onRemoveKeyword,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

/** 状态行：匹配结果或失败原因；失败细节单独一行小字，便于排查但不喧宾夺主 */
@Composable
private fun DanmakuStateDetailRow(state: DanmakuUiState) {
    val detail = (state as? DanmakuUiState.Failed)?.detail
    if (detail.isNullOrBlank()) return
    Text(
        text = detail,
        color = Color.White.copy(alpha = 0.5f),
        style = MaterialTheme.typography.bodySmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

@Composable
private fun danmakuStatusText(state: DanmakuUiState): String = when (state) {
    // 开关关闭时不需要状态文案：开关自身已表达当前状态
    DanmakuUiState.Disabled -> ""
    DanmakuUiState.NotConfigured -> "请在设置 → 弹幕中填写 Dandan API"
    DanmakuUiState.Loading -> stringResource(R.string.danmaku_state_loading)
    DanmakuUiState.NoMatch -> stringResource(R.string.danmaku_state_no_match)
    is DanmakuUiState.Failed -> stringResource(R.string.danmaku_state_failed)
    is DanmakuUiState.Ready -> if (state.items.isEmpty()) {
        stringResource(R.string.danmaku_state_empty)
    } else {
        stringResource(R.string.danmaku_state_matched, state.episode.animeTitle, state.episode.episodeTitle)
    }
}
