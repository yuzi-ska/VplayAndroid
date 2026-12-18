/*
 * 创建时间：2026-09-24 10:30:00
 *
 * 首页三个来源筛选（精选轮播 / 继续观看 / 最新媒体）共用的选择控件：
 * 按钮行入口 + ModalBottomSheet 多选列表。三处只有标题与状态不同，交互与样式完全一致。
 */

package com.vplay.android.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vplay.android.domain.model.View

/**
 * 来源选择入口：按钮行形态，点击弹 ModalBottomSheet 选择。
 * 状态文案随选择实时变化：空选=全部库（默认），非空=已选 N 个库。
 */
@Composable
internal fun HomeSourceButtonRow(
    title: String,
    contentDescription: String,
    selectedViewIds: List<String>,
    onClick: () -> Unit,
) {
    val selectedCount = selectedViewIds.size
    val statusText = if (selectedCount == 0) {
        "全部媒体库"
    } else {
        "已选 $selectedCount 个库"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 来源选择 Sheet：ModalBottomSheet + ListItem + Checkbox。
 * 每个媒体库直接多选 toggle；空列表 = 全部库（所有库默认勾选）。
 * collectionType 映射为中文副标题（movies→电影 / tvshows→剧集）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeSourceSelectionSheet(
    title: String,
    libraryViews: List<View>,
    selectedViewIds: List<String>,
    onToggle: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val selectedIdSet = selectedViewIds.toSet()
    // 空列表 = 全部库模式：所有库视觉上都勾选（ViewModel.toggleHomeSourceView 会处理排除逻辑）
    val allSelected = selectedIdSet.isEmpty()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        )
        if (libraryViews.isEmpty()) {
            Text(
                text = "未加载到媒体库，请确认已登录并重试",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp),
            )
        } else {
            // 各媒体库多选：全部模式下所有库默认勾选
            libraryViews.forEach { view ->
                val checked = allSelected || view.id in selectedIdSet
                ListItem(
                    headlineContent = { Text(view.name.ifBlank { view.id }) },
                    supportingContent = { Text(collectionTypeLabel(view.collectionType)) },
                    leadingContent = {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { onToggle(view.id) },
                        )
                    },
                    modifier = Modifier.clickable { onToggle(view.id) },
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            OutlinedButton(
                onClick = onReset,
                enabled = !allSelected,
            ) {
                Text("恢复默认（全部库）")
            }
        }
        Text(
            text = "默认全部库参与；取消勾选即排除该库，下次回到首页生效",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        )
    }
}

/** collectionType 映射为中文本名，未知类型回退「媒体库」 */
private fun collectionTypeLabel(collectionType: String?): String = when (collectionType?.lowercase()) {
    "movies" -> "电影"
    "tvshows" -> "剧集"
    "music" -> "音乐"
    "boxsets" -> "合集"
    else -> "媒体库"
}
