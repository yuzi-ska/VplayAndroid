/*
 * 创建时间：2026-06-24 18:00:00
 *
 * Vplay 错误状态组件：统一的错误显示和重试界面。
 *
 * 设计原则：
 * - 使用 VplayOutlinedCard 包裹（Expressive 大圆角）
 * - 显示错误图标和消息
 * - 提供重试按钮
 *
 * 为什么单独封装：
 * - 多个屏幕（Login、Library、Detail）都需要错误状态
 * - 统一视觉风格和重试交互
 */

package com.vplay.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * 错误状态组件
 *
 * @param modifier Modifier
 * @param message 错误消息（面向用户的中文文案，不含技术原文）
 * @param retryText 重试按钮文本，默认"重试"
 * @param onRetry 重试回调，null 时不显示重试按钮
 * @param secondaryText 次要操作文本，与 onSecondaryAction 同时非空才显示
 * @param onSecondaryAction 次要操作回调（如错误页的账号入口）
 * @param detail 原始报错原文，非空时给「查看详细」入口；只在这个弹窗里出现
 */
@Composable
fun ErrorState(
    modifier: Modifier = Modifier,
    message: String,
    retryText: String = "重试",
    onRetry: (() -> Unit)? = null,
    secondaryText: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    detail: String? = null,
) {
    var showDetail by remember { mutableStateOf(false) }
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        VplayOutlinedCard {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.error,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                if (onRetry != null) {
                    Spacer(modifier = Modifier.height(24.dp))
                    Button(onClick = onRetry) {
                        Text(retryText)
                    }
                }
                if (secondaryText != null && onSecondaryAction != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(onClick = onSecondaryAction) {
                        Text(secondaryText)
                    }
                }
                if (detail != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(onClick = { showDetail = true }) {
                        Text("查看详细")
                    }
                }
            }
        }
    }

    if (detail != null) {
        ErrorDetailDialog(
            detail = detail,
            show = showDetail,
            onDismiss = { showDetail = false },
        )
    }
}

/**
 * 错误详细弹窗：全仓唯一一份，其它错误渲染点直接复用。
 * 原文可滚动、可长按选择复制，用户要能拿去发工单。
 */
@Composable
internal fun ErrorDetailDialog(
    detail: String,
    show: Boolean = true,
    onDismiss: () -> Unit,
) {
    if (!show) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("错误详细") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                SelectionContainer {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
}
