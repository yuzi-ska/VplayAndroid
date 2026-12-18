/*
 * 创建时间：2026-09-25 14:25:00
 *
 * 播放器弹幕面板：状态行 + 显示参数（开关/字号/密度/不透明度/显示区域/速度）+ 屏蔽词。
 *
 * 动态生效约定：滑块拖动中回调 [onPreview] 只改界面状态（渲染层立即重排/改属性），
 * 松手回调 [onCommit] 才落盘；开关与屏蔽词属于离散操作，改完立即落盘。
 */

package com.vplay.android.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplay.android.R
import com.vplay.android.data.settings.DANMAKU_DENSITY_MAX_PERCENT
import com.vplay.android.data.settings.DANMAKU_DENSITY_MIN_PERCENT
import com.vplay.android.data.settings.DANMAKU_DENSITY_STEP_PERCENT
import com.vplay.android.data.settings.DANMAKU_DISPLAY_AREA_MAX_PERCENT
import com.vplay.android.data.settings.DANMAKU_DISPLAY_AREA_MIN_PERCENT
import com.vplay.android.data.settings.DANMAKU_DISPLAY_AREA_STEP_PERCENT
import com.vplay.android.data.settings.DANMAKU_FONT_SCALE_MAX_PERCENT
import com.vplay.android.data.settings.DANMAKU_FONT_SCALE_MIN_PERCENT
import com.vplay.android.data.settings.DANMAKU_FONT_SCALE_STEP_PERCENT
import com.vplay.android.data.settings.DANMAKU_OPACITY_MAX_PERCENT
import com.vplay.android.data.settings.DANMAKU_OPACITY_MIN_PERCENT
import com.vplay.android.data.settings.DANMAKU_OPACITY_STEP_PERCENT
import com.vplay.android.data.settings.DANMAKU_SPEED_MAX_PERCENT
import com.vplay.android.data.settings.DANMAKU_SPEED_MIN_PERCENT
import com.vplay.android.data.settings.DANMAKU_SPEED_STEP_PERCENT
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.danmakuSliderSteps
import com.vplay.android.data.settings.snapDanmakuPercent
import com.vplay.android.ui.components.VplaySlider

@Composable
internal fun PlayerDanmakuSheet(
    state: DanmakuUiState,
    preferences: DanmakuPreferences,
    onDismiss: () -> Unit,
    onEnabledChanged: (Boolean) -> Unit,
    onPreview: (DanmakuPreferences) -> Unit,
    onCommit: () -> Unit,
    onAddKeyword: (String) -> Unit,
    onRemoveKeyword: (String) -> Unit,
    modifier: Modifier = Modifier,
    presentation: PlayerOptionSheetPresentation = PlayerOptionSheetPresentation.BottomSheet,
) {
    var keywordInput by remember { mutableStateOf("") }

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

            DanmakuSliderRow(
                title = stringResource(R.string.danmaku_font_size),
                valuePercent = preferences.fontScalePercent,
                minPercent = DANMAKU_FONT_SCALE_MIN_PERCENT,
                maxPercent = DANMAKU_FONT_SCALE_MAX_PERCENT,
                stepPercent = DANMAKU_FONT_SCALE_STEP_PERCENT,
                onChange = { onPreview(preferences.copy(fontScalePercent = it)) },
                onFinish = onCommit,
            )
            DanmakuSliderRow(
                title = stringResource(R.string.danmaku_density),
                valuePercent = preferences.densityPercent,
                minPercent = DANMAKU_DENSITY_MIN_PERCENT,
                maxPercent = DANMAKU_DENSITY_MAX_PERCENT,
                stepPercent = DANMAKU_DENSITY_STEP_PERCENT,
                hint = stringResource(R.string.danmaku_density_hint),
                onChange = { onPreview(preferences.copy(densityPercent = it)) },
                onFinish = onCommit,
            )
            DanmakuSliderRow(
                title = stringResource(R.string.danmaku_opacity),
                valuePercent = preferences.opacityPercent,
                minPercent = DANMAKU_OPACITY_MIN_PERCENT,
                maxPercent = DANMAKU_OPACITY_MAX_PERCENT,
                stepPercent = DANMAKU_OPACITY_STEP_PERCENT,
                onChange = { onPreview(preferences.copy(opacityPercent = it)) },
                onFinish = onCommit,
            )
            DanmakuSliderRow(
                title = stringResource(R.string.danmaku_display_area),
                valuePercent = preferences.displayAreaPercent,
                minPercent = DANMAKU_DISPLAY_AREA_MIN_PERCENT,
                maxPercent = DANMAKU_DISPLAY_AREA_MAX_PERCENT,
                stepPercent = DANMAKU_DISPLAY_AREA_STEP_PERCENT,
                hint = stringResource(R.string.danmaku_display_area_hint),
                onChange = { onPreview(preferences.copy(displayAreaPercent = it)) },
                onFinish = onCommit,
            )
            DanmakuSliderRow(
                title = stringResource(R.string.danmaku_speed),
                valuePercent = preferences.speedPercent,
                minPercent = DANMAKU_SPEED_MIN_PERCENT,
                maxPercent = DANMAKU_SPEED_MAX_PERCENT,
                stepPercent = DANMAKU_SPEED_STEP_PERCENT,
                hint = stringResource(R.string.danmaku_speed_hint),
                onChange = { onPreview(preferences.copy(speedPercent = it)) },
                onFinish = onCommit,
            )

            Spacer(modifier = Modifier.height(12.dp))
            DanmakuBlockedKeywords(
                keywords = preferences.blockedKeywords,
                input = keywordInput,
                onInputChange = { keywordInput = it },
                onAdd = {
                    onAddKeyword(keywordInput)
                    keywordInput = ""
                },
                onRemove = onRemoveKeyword,
            )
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

/** 屏蔽词 chip：点整块即删除；用 Surface 自绘而非 Material3 的 Chip（后者会带入整套 chip 组件实现） */
@Composable
private fun DanmakuKeywordChip(keyword: String, onRemove: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.White.copy(alpha = 0.12f),
        contentColor = Color.White,
        modifier = Modifier.clickable(onClick = onRemove),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        ) {
            Text(text = keyword, style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.size(4.dp))
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.danmaku_remove_keyword),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * 弹幕参数滑块：拖动中只回调预览、松手才回调落盘（与设置页缓存上限滑块同一模式）。
 * 用 [VplaySlider]：竖向滑动不改值、不吞手势，横屏下面板滚动不受滑块区域阻挡。
 */
@Composable
private fun DanmakuSliderRow(
    title: String,
    valuePercent: Int,
    minPercent: Int,
    maxPercent: Int,
    stepPercent: Int,
    onChange: (Int) -> Unit,
    onFinish: () -> Unit,
    hint: String? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.danmaku_percent_value, valuePercent),
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        VplaySlider(
            value = valuePercent.toFloat(),
            onValueChange = { raw ->
                onChange(snapDanmakuPercent(raw, minPercent, maxPercent, stepPercent))
            },
            onValueChangeFinished = onFinish,
            valueRange = minPercent.toFloat()..maxPercent.toFloat(),
            steps = danmakuSliderSteps(minPercent, maxPercent, stepPercent),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        hint?.let { text ->
            Text(
                text = text,
                color = Color.White.copy(alpha = 0.5f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun DanmakuBlockedKeywords(
    keywords: List<String>,
    input: String,
    onInputChange: (String) -> Unit,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text = stringResource(R.string.danmaku_blocked_keywords),
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.danmaku_blocked_input_hint),
                        color = Color.White.copy(alpha = 0.4f),
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color.White.copy(alpha = 0.6f),
                    unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                    cursorColor = Color.White,
                ),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAdd, enabled = input.isNotBlank()) {
                Text(text = stringResource(R.string.danmaku_add_keyword), color = Color.White)
            }
        }
        if (keywords.isEmpty()) {
            Text(
                text = stringResource(R.string.danmaku_blocked_empty),
                color = Color.White.copy(alpha = 0.5f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(keywords, key = { it }) { keyword ->
                    DanmakuKeywordChip(keyword = keyword, onRemove = { onRemove(keyword) })
                }
            }
        }
    }
}
