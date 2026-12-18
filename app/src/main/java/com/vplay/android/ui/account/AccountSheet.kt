/*
 * 创建时间：2026-07-10 00:00:00
 *
 * 首页账号管理 BottomSheet：复用原项目的列表、添加、编辑和删除操作。
 */

package com.vplay.android.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.contentType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.ui.components.AccountAvatar
import com.vplay.android.ui.components.ErrorDetailDialog
import com.vplay.android.ui.components.PasswordKeyboardOptions
import com.vplay.android.ui.components.PlainHttpWarning
import com.vplay.android.ui.components.ServerUrlKeyboardOptions
import com.vplay.android.ui.components.UsernameKeyboardOptions
import com.vplay.android.ui.components.serverUrlDisplayLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSheet(
    viewModel: AccountViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var mode by remember {
        mutableStateOf<AccountSheetMode>(AccountSheetMode.LIST)
    }
    var editingAccount by remember { mutableStateOf<EmbySession?>(null) }
    var deleteCandidate by remember { mutableStateOf<EmbySession?>(null) }
    // 「查看详细」弹窗的原文；账号操作失败时才有值
    var detailDialog by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                AccountEvent.AccountChanged,
                is AccountEvent.AccountUpdated -> {
                    mode = AccountSheetMode.LIST
                    editingAccount = null
                }
                AccountEvent.LoggedOut -> onDismiss()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
    ) {
        when (val state = uiState) {
            AccountUiState.Loading -> {
                CircularProgressIndicator(
                    modifier = Modifier.padding(40.dp),
                )
            }
            is AccountUiState.Error -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(state.message, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = viewModel::load) {
                        Text("重试")
                    }
                    if (state.detail != null) {
                        TextButton(onClick = { detailDialog = state.detail }) {
                            Text("查看详细")
                        }
                    }
                }
            }
            is AccountUiState.LoggedOut -> {
                CircularProgressIndicator(
                    modifier = Modifier.padding(40.dp),
                )
            }
            is AccountUiState.Ready -> {
                when (mode) {
                    AccountSheetMode.LIST -> AccountListContent(
                        state = state,
                        onAdd = { mode = AccountSheetMode.ADD },
                        onSwitch = viewModel::switchAccount,
                        onEdit = {
                            editingAccount = it
                            mode = AccountSheetMode.EDIT
                        },
                        onDelete = { deleteCandidate = it },
                        onLogout = viewModel::logout,
                    )
                    AccountSheetMode.ADD -> AccountForm(
                        title = "添加账号",
                        account = null,
                        isSubmitting = state.isSubmitting,
                        errorMessage = state.errorMessage,
                        errorDetail = state.errorDetail,
                        onShowDetail = { detailDialog = it },
                        onBack = { mode = AccountSheetMode.LIST },
                        onSubmit = { serverUrl, username, password, alias ->
                            viewModel.addAccount(serverUrl, username, password, alias)
                        },
                    )
                    AccountSheetMode.EDIT -> AccountForm(
                        title = "编辑账号",
                        account = editingAccount,
                        isSubmitting = state.isSubmitting,
                        errorMessage = state.errorMessage,
                        errorDetail = state.errorDetail,
                        onShowDetail = { detailDialog = it },
                        onBack = { mode = AccountSheetMode.LIST },
                        onSubmit = { serverUrl, username, password, alias ->
                            editingAccount?.let {
                                viewModel.updateAccount(it, serverUrl, username, password, alias)
                            }
                        },
                    )
                }
            }
        }
    }

    detailDialog?.let { detail ->
        ErrorDetailDialog(detail = detail, onDismiss = { detailDialog = null })
    }

    deleteCandidate?.let { account ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("删除账号") },
            text = { Text("删除后不会再保留该账号的本机登录记录。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteCandidate = null
                        viewModel.deleteAccount(account)
                    },
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun AccountListContent(
    state: AccountUiState.Ready,
    onAdd: () -> Unit,
    onSwitch: (EmbySession) -> Unit,
    onEdit: (EmbySession) -> Unit,
    onDelete: (EmbySession) -> Unit,
    onLogout: () -> Unit,
) {
    var openMenuKey by remember { mutableStateOf<String?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
    ) {
        Text(
            text = "账号",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            state.accounts.forEach { account ->
                val isCurrent = state.currentAccount?.let { accountKey(it) == accountKey(account) } == true
                ListItem(
                    modifier = Modifier.clickable(
                        enabled = !isCurrent && !state.isSubmitting,
                        onClick = { onSwitch(account) },
                    ),
                    leadingContent = {
                        AccountAvatar(session = account, size = 42.dp)
                    },
                    headlineContent = {
                        Text(account.displayAlias.ifBlank { account.username.ifBlank { "Emby" } })
                    },
                    supportingContent = {
                        // 协议与明文标记同登录页账号列表：风险不能只在某一块 UI 上被藏起来
                        Text(serverUrlDisplayLabel(account.serverUrl))
                    },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isCurrent) {
                                FilterChip(
                                    selected = true,
                                    onClick = {},
                                    label = { Text("当前") },
                                )
                            }
                            IconButton(
                                onClick = { openMenuKey = accountKey(account) },
                                enabled = !state.isSubmitting,
                            ) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "账号操作")
                            }
                            DropdownMenu(
                                expanded = openMenuKey == accountKey(account),
                                onDismissRequest = { openMenuKey = null },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("编辑") },
                                    onClick = {
                                        openMenuKey = null
                                        onEdit(account)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("删除") },
                                    onClick = {
                                        openMenuKey = null
                                        onDelete(account)
                                    },
                                )
                            }
                        }
                    },
                )
            }
        }
        Button(
            onClick = onAdd,
            enabled = !state.isSubmitting,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(modifier = Modifier.padding(horizontal = 4.dp))
            Text("添加账号")
        }
        TextButton(
            onClick = onLogout,
            enabled = !state.isSubmitting,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            Text("退出当前账号")
        }
    }
}

@Composable
private fun AccountForm(
    title: String,
    account: EmbySession?,
    isSubmitting: Boolean,
    errorMessage: String?,
    errorDetail: String?,
    onShowDetail: (String) -> Unit,
    onBack: () -> Unit,
    onSubmit: (serverUrl: String, username: String, password: String, alias: String) -> Unit,
) {
    var serverUrl by remember(title, account) { mutableStateOf(account?.serverUrl.orEmpty()) }
    var username by remember(title, account) { mutableStateOf(account?.username.orEmpty()) }
    var password by remember(title, account) { mutableStateOf("") }
    var alias by remember(title, account) { mutableStateOf(account?.displayAlias.orEmpty()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack, enabled = !isSubmitting) {
                Text("返回")
            }
        }
        OutlinedTextField(
            value = alias,
            onValueChange = { alias = it },
            label = { Text("别名（可选）") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !isSubmitting,
        )
        OutlinedTextField(
            value = serverUrl,
            onValueChange = { serverUrl = it },
            label = { Text("服务器地址") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !isSubmitting,
            keyboardOptions = ServerUrlKeyboardOptions.copy(imeAction = ImeAction.Next),
        )
        PlainHttpWarning(serverUrl = serverUrl, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("用户名") },
            modifier = Modifier
                .fillMaxWidth()
                .contentType(ContentType.Username),
            singleLine = true,
            enabled = !isSubmitting,
            keyboardOptions = UsernameKeyboardOptions.copy(imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(if (account == null) "密码（可选）" else "密码") },
            modifier = Modifier
                .fillMaxWidth()
                .contentType(ContentType.Password),
            singleLine = true,
            enabled = !isSubmitting,
            // 保留：isPassword（a11y 掩码 + 禁复制菜单）来自它，删了明文能进剪贴板
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = PasswordKeyboardOptions.copy(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (!isSubmitting) onSubmit(serverUrl, username, password, alias)
                },
            ),
        )
        if (account != null) {
            Text(
                text = "输入密码将重新认证并刷新当前连接；只改别名不会重新认证；改服务器或用户名必须重输密码。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        errorMessage?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
            if (errorDetail != null) {
                TextButton(onClick = { onShowDetail(errorDetail) }) {
                    Text("查看详细")
                }
            }
        }
        Button(
            onClick = { onSubmit(serverUrl, username, password, alias) },
            enabled = !isSubmitting,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isSubmitting) {
                CircularProgressIndicator(
                    modifier = Modifier.height(20.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Text(if (account == null) "登录并切换" else "保存")
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

private enum class AccountSheetMode {
    LIST,
    ADD,
    EDIT,
}
