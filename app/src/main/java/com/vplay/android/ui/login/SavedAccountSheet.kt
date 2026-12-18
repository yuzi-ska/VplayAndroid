/*
 * 创建时间：2026-11-05 21:00:00
 *
 * 登录页本机账号弹层：账号多时在弹层内滚动，点选填入、长按删除；
 * 删除失败等账号管理错误的可见提示也收敛在这里，不串到登录表单。
 */

package com.vplay.android.ui.login

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.ui.components.AccountAvatar
import com.vplay.android.ui.components.serverUrlDisplayLabel

/** 本机账号弹层：账号多时在弹层内滚动，点选填入、长按删除 */
@Composable
internal fun SavedAccountSheet(
    accounts: List<EmbySession>,
    errorMessage: String?,
    onSelect: (EmbySession) -> Unit,
    onLongPress: (EmbySession) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "选择本机账号",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Text(
                text = "点选填入服务器与用户名，长按可删除本机记录",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
            )
            if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .padding(bottom = 16.dp),
            ) {
                items(accounts, key = { "${it.serverUrl}::${it.userId}" }) { account ->
                    ListItem(
                        modifier = Modifier.combinedClickable(
                            onLongClickLabel = "删除本机账号",
                            onClick = { onSelect(account) },
                            onLongClick = { onLongPress(account) },
                        ),
                        leadingContent = { AccountAvatar(session = account, size = 42.dp) },
                        headlineContent = { Text(accountDisplayName(account)) },
                        // 协议必须保留：http 是明文连接，剥掉前缀等于把风险藏起来
                        supportingContent = { Text(serverUrlDisplayLabel(account.serverUrl)) },
                    )
                }
            }
        }
    }
}

/** 账号展示名：别名优先，其次用户名，都没有时退回 Emby */
private fun accountDisplayName(account: EmbySession): String =
    account.displayAlias.ifBlank { account.username.ifBlank { "Emby" } }
