package com.vplay.android.ui.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import com.vplay.android.data.settings.DanmakuChange
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.danmakuSliderSteps
import com.vplay.android.data.settings.snapDanmakuPercent

/** 设置页和播放面板共用所有滑块、档位和屏蔽词操作。 */
@Composable
internal fun DanmakuControls(
    preferences: DanmakuPreferences,
    onPreview: (DanmakuChange) -> Unit,
    onCommit: () -> Unit,
    onAddKeyword: (String) -> Unit,
    onRemoveKeyword: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var keywordInput by remember { mutableStateOf("") }
    Column(modifier = modifier.fillMaxWidth()) {
        DanmakuSliderRow(
            title = stringResource(R.string.danmaku_font_size),
            valuePercent = preferences.fontScalePercent,
            minPercent = DANMAKU_FONT_SCALE_MIN_PERCENT,
            maxPercent = DANMAKU_FONT_SCALE_MAX_PERCENT,
            stepPercent = DANMAKU_FONT_SCALE_STEP_PERCENT,
            onChange = { value -> onPreview { it.copy(fontScalePercent = value) } },
            onFinish = onCommit,
        )
        DanmakuSliderRow(
            title = stringResource(R.string.danmaku_density),
            valuePercent = preferences.densityPercent,
            minPercent = DANMAKU_DENSITY_MIN_PERCENT,
            maxPercent = DANMAKU_DENSITY_MAX_PERCENT,
            stepPercent = DANMAKU_DENSITY_STEP_PERCENT,
            hint = stringResource(R.string.danmaku_density_hint),
            onChange = { value -> onPreview { it.copy(densityPercent = value) } },
            onFinish = onCommit,
        )
        DanmakuSliderRow(
            title = stringResource(R.string.danmaku_opacity),
            valuePercent = preferences.opacityPercent,
            minPercent = DANMAKU_OPACITY_MIN_PERCENT,
            maxPercent = DANMAKU_OPACITY_MAX_PERCENT,
            stepPercent = DANMAKU_OPACITY_STEP_PERCENT,
            onChange = { value -> onPreview { it.copy(opacityPercent = value) } },
            onFinish = onCommit,
        )
        DanmakuSliderRow(
            title = stringResource(R.string.danmaku_display_area),
            valuePercent = preferences.displayAreaPercent,
            minPercent = DANMAKU_DISPLAY_AREA_MIN_PERCENT,
            maxPercent = DANMAKU_DISPLAY_AREA_MAX_PERCENT,
            stepPercent = DANMAKU_DISPLAY_AREA_STEP_PERCENT,
            hint = stringResource(
                if (preferences.displayAreaPercent == DANMAKU_DISPLAY_AREA_MIN_PERCENT) {
                    R.string.danmaku_single_row_hint
                } else {
                    R.string.danmaku_display_area_hint
                },
            ),
            onChange = { value -> onPreview { it.copy(displayAreaPercent = value) } },
            onFinish = onCommit,
        )
        DanmakuSliderRow(
            title = stringResource(R.string.danmaku_speed),
            valuePercent = preferences.speedPercent,
            minPercent = DANMAKU_SPEED_MIN_PERCENT,
            maxPercent = DANMAKU_SPEED_MAX_PERCENT,
            stepPercent = DANMAKU_SPEED_STEP_PERCENT,
            hint = stringResource(R.string.danmaku_speed_hint),
            onChange = { value -> onPreview { it.copy(speedPercent = value) } },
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
    }
}

/** 屏蔽词 chip：点整块即删除；用 Surface 自绘而非 Material3 的 Chip（后者会带入整套 chip 组件实现） */
@Composable
private fun DanmakuKeywordChip(keyword: String, onRemove: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
        contentColor = MaterialTheme.colorScheme.onSurface,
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
            .padding(vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.danmaku_percent_value, valuePercent),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            modifier = Modifier.fillMaxWidth(),
        )
        hint?.let { text ->
            Text(
                text = text,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.danmaku_blocked_keywords),
            color = MaterialTheme.colorScheme.onSurface,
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAdd, enabled = input.isNotBlank()) {
                Text(text = stringResource(R.string.danmaku_add_keyword), color = MaterialTheme.colorScheme.primary)
            }
        }
        if (keywords.isEmpty()) {
            Text(
                text = stringResource(R.string.danmaku_blocked_empty),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
