/*
 * 创建时间：2026-06-24 20:30:00
 *
 * 登录屏幕：只处理 Emby 服务器地址、用户名和密码的手动登录。
 * 启动会话检查在 MainActivity 的 Splash 阶段完成，避免已登录用户看到登录页闪现。
 */

package com.vplay.android.ui.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.contentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.ui.components.ErrorDetailDialog
import com.vplay.android.ui.components.PasswordKeyboardOptions
import com.vplay.android.ui.components.PlainHttpWarning
import com.vplay.android.ui.components.ServerUrlKeyboardOptions
import com.vplay.android.ui.components.UsernameKeyboardOptions

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    viewModel: LoginViewModel,
    onLoginSuccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val savedAccounts by viewModel.savedAccounts.collectAsStateWithLifecycle()
    val savedAccountsError by viewModel.savedAccountsError.collectAsStateWithLifecycle()
    var serverUrl by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showAccountSheet by remember { mutableStateOf(false) }
    var pendingPasswordFocus by remember { mutableStateOf(false) }
    var pendingDeleteAccount by remember { mutableStateOf<EmbySession?>(null) }
    var errorDetailDialog by remember { mutableStateOf<String?>(null) }
    val passwordFocusRequester = remember { FocusRequester() }

    LaunchedEffect(uiState) {
        if (uiState is LoginUiState.Success) {
            onLoginSuccess()
        }
    }

    // 账号删空后入口已隐藏，弹层也要一起收起
    LaunchedEffect(savedAccounts.isEmpty()) {
        if (savedAccounts.isEmpty()) {
            showAccountSheet = false
        }
    }

    // 弹层收起后再要点回密码框：在 onSelect 里同帧请求会被仍在退场的弹层窗口吞掉
    LaunchedEffect(pendingPasswordFocus) {
        if (pendingPasswordFocus) {
            pendingPasswordFocus = false
            passwordFocusRequester.requestFocus()
        }
    }

    val isLoading = uiState is LoginUiState.Loading
    val loginError = uiState as? LoginUiState.Error
    val errorMessage = loginError?.message ?: loginError?.messageRes?.let { stringResource(it) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("登录 Vplay") })
        },
        modifier = modifier,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            ) {
                Text(
                    text = "Vplay",
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.primary,
                )

                Spacer(modifier = Modifier.height(32.dp))

                // 账号再多也只占一行入口：选择放进底部弹层，避免登录页被平铺账号挤满
                if (savedAccounts.isNotEmpty()) {
                    OutlinedCard(
                        onClick = {
                            viewModel.clearSavedAccountsError()
                            showAccountSheet = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ListItem(
                            headlineContent = { Text("本机账号") },
                            supportingContent = {
                                Text("已保存 ${savedAccounts.size} 个账号，点此选择")
                            },
                            trailingContent = {
                                Icon(
                                    imageVector = Icons.Filled.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }

                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("服务器地址") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !isLoading,
                    keyboardOptions = ServerUrlKeyboardOptions.copy(imeAction = ImeAction.Next),
                    placeholder = { Text("https://emby.example.com") },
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
                    enabled = !isLoading,
                    keyboardOptions = UsernameKeyboardOptions.copy(imeAction = ImeAction.Next),
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(passwordFocusRequester)
                        .contentType(ContentType.Password),
                    singleLine = true,
                    enabled = !isLoading,
                    // 保留：isPassword（a11y 掩码 + 禁复制菜单）来自它，删了明文能进剪贴板
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = PasswordKeyboardOptions.copy(imeAction = ImeAction.Done),
                    // 与「登录」按钮同一条路径；request 在途时忽略连按
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (!isLoading) viewModel.login(serverUrl, username, password)
                        },
                    ),
                )

                Spacer(modifier = Modifier.height(8.dp))

                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    loginError?.detail?.let { detail ->
                        TextButton(onClick = { errorDetailDialog = detail }) {
                            Text("查看详细")
                        }
                    }
                }

                Button(
                    onClick = { viewModel.login(serverUrl, username, password) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isLoading,
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.height(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text("登录")
                    }
                }
            }
        }
    }

    if (showAccountSheet) {
        SavedAccountSheet(
            accounts = savedAccounts,
            errorMessage = savedAccountsError,
            onSelect = { account ->
                viewModel.clearError()
                serverUrl = account.serverUrl
                username = account.username
                password = ""
                showAccountSheet = false
                // 弹层收起后再要点回密码框，让键盘直接弹出（沿用平铺 chip 时的预填体验）
                pendingPasswordFocus = true
            },
            onLongPress = { pendingDeleteAccount = it },
            onDismiss = {
                showAccountSheet = false
                viewModel.clearSavedAccountsError()
            },
        )
    }

    errorDetailDialog?.let { detail ->
        ErrorDetailDialog(detail = detail, onDismiss = { errorDetailDialog = null })
    }

    pendingDeleteAccount?.let { account ->
        AlertDialog(
            onDismissRequest = { pendingDeleteAccount = null },
            title = { Text("删除本机账号") },
            text = { Text("只删除本机保存的登录记录，不影响服务器上的账号。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteAccount = null
                        viewModel.removeSavedAccount(account)
                    },
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteAccount = null }) {
                    Text("取消")
                }
            },
        )
    }
}
