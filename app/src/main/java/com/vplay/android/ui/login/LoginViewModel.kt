package com.vplay.android.ui.login

import com.vplay.android.R
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.errorDetail
import com.vplay.android.core.network.userFacingErrorMessage
import com.vplay.android.core.util.UrlUtil
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.ui.account.accountKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

sealed interface LoginUiState {
    data object Idle : LoginUiState
    data object Loading : LoginUiState
    data object Success : LoginUiState
    data class Error(
        val message: String? = null,
        val messageRes: Int? = null,
        // 「查看详细」用的原始报错，只进详情弹窗，不拼进 message
        val detail: String? = null,
    ) : LoginUiState
}

class LoginViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<LoginUiState>(LoginUiState.Idle)
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    // 本机已保存账号：登录页快捷入口只预填服务器地址与用户名，密码按项目边界不落盘
    private val _savedAccounts = MutableStateFlow<List<EmbySession>>(emptyList())
    val savedAccounts: StateFlow<List<EmbySession>> = _savedAccounts.asStateFlow()

    // 账号管理类操作的可见错误（如删除失败）；与登录表单错误分开，避免串到密码框下方
    private val _savedAccountsError = MutableStateFlow<String?>(null)
    val savedAccountsError: StateFlow<String?> = _savedAccountsError.asStateFlow()

    init {
        viewModelScope.launch {
            // 账号列表读取失败不阻塞手动登录，保持空列表，但必须留诊断日志
            runCatchingCancellable { sessionRepository.loadAccounts() }
                .onSuccess { _savedAccounts.value = it }
                .onFailure { e -> Logger.w(TAG, "Load saved accounts failed", e) }
        }
    }

    /**
     * 删除本机账号记录：只清本机保存的登录信息，服务器账号不受影响。
     * 失败时保留原列表并在账号弹层内提示，用户仍可点选该账号手动登录。
     */
    fun removeSavedAccount(account: EmbySession) {
        viewModelScope.launch {
            _savedAccountsError.value = null
            // 登录页只在无活动会话时展示；显式 false 与语义对齐：删的是已保存记录，不动当前会话
            runCatchingCancellable { sessionRepository.removeAccount(account, clearActiveSession = false) }
                .onSuccess {
                    // 与仓储去重口径一致：serverUrl + userId，避免对象字段变化导致删了却还留在列表
                    val targetKey = accountKey(account)
                    _savedAccounts.value = _savedAccounts.value.filterNot {
                        accountKey(it) == targetKey
                    }
                }
                .onFailure { e ->
                    // 不记录账号/服务器地址：release 的 WARN 会进设备日志，避免带出个人标识
                    Logger.w(TAG, "Remove saved account failed", e)
                    _savedAccountsError.value = "删除失败，请重试"
                }
        }
    }

    fun clearSavedAccountsError() {
        _savedAccountsError.value = null
    }

    /** 选中有保存账号后清掉上一次失败提示，避免“换了账号还挂着旧错误” */
    fun clearError() {
        if (_uiState.value is LoginUiState.Error) {
            _uiState.value = LoginUiState.Idle
        }
    }

    /** 认证与持久化成功后才发布 Success；取消不转换成登录失败。 */
    fun login(serverUrl: String, username: String, password: String) {
        val trimmedUrl = serverUrl.trim()
        val trimmedUser = username.trim()
        if (trimmedUrl.isEmpty() || trimmedUser.isEmpty()) {
            _uiState.value = LoginUiState.Error(messageRes = R.string.login_required_fields)
            return
        }
        // 裸主机:端口不是合法 URL，落到网络层只会变成「登录失败」；先给地址格式的明确文案
        if (!UrlUtil.isAbsoluteHttpUrl(trimmedUrl)) {
            _uiState.value = LoginUiState.Error(messageRes = R.string.login_invalid_server_url)
            return
        }
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            try {
                // 无密码账号不发送空密码字段。
                val session = embyRepository.authenticateByName(
                    serverUrl = trimmedUrl,
                    username = trimmedUser,
                    password = password.takeIf { it.isNotBlank() }
                )
                sessionRepository.saveSession(session)
                _uiState.value = LoginUiState.Success
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.net.ProtocolException) {
                _uiState.value = LoginUiState.Error(messageRes = R.string.login_server_protocol_failed)
            } catch (e: Exception) {
                // 异常原文只进日志：UI 上只给中文原因 + 状态码
                Logger.w(TAG, "Login failed", e)
                _uiState.value = LoginUiState.Error(
                    // 401 在登录流程里是账号或密码错误，不是“登录已失效”；404 多半是地址填错
                    message = userFacingErrorMessage(
                        e,
                        fallback = "登录失败，请重试",
                        unauthorizedMessage = "用户名或密码错误，请重试",
                        notFoundMessage = "服务器地址可能无效，请检查地址",
                    ),
                    messageRes = R.string.login_failed,
                    detail = errorDetail(e),
                )
            }
        }
    }

    private companion object {
        const val TAG = "LoginViewModel"
    }
}
