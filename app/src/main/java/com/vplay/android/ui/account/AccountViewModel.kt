/*
 * 创建时间：2026-07-10 00:00:00
 *
 * 账号 ViewModel：管理本机保存的 Emby 账号和当前活动会话。
 */

package com.vplay.android.ui.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.core.network.authoredMessageOrFallback
import com.vplay.android.core.network.errorDetail
import com.vplay.android.core.network.userFacingErrorMessage
import com.vplay.android.core.util.UrlUtil
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.cache.ContentCacheStore
import com.vplay.android.data.cache.ImageCacheManager
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface AccountUiState {
    data object Loading : AccountUiState

    data class Ready(
        val currentAccount: EmbySession?,
        val accounts: List<EmbySession>,
        val isSubmitting: Boolean = false,
        val errorMessage: String? = null,
        // 「查看详细」用的原始报错，只进详情弹窗，不拼进 errorMessage
        val errorDetail: String? = null,
    ) : AccountUiState

    data class Error(val message: String, val detail: String? = null) : AccountUiState

    data class LoggedOut(val accounts: List<EmbySession>) : AccountUiState
}

sealed interface AccountEvent {
    data object AccountChanged : AccountEvent
    data class AccountUpdated(
        val account: EmbySession,
        val isCurrent: Boolean,
    ) : AccountEvent
    data object LoggedOut : AccountEvent
}

class AccountViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository,
    private val contentCache: ContentCacheStore? = null,
    private val imageCacheManager: ImageCacheManager? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow<AccountUiState>(AccountUiState.Loading)
    val uiState: StateFlow<AccountUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<AccountEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<AccountEvent> = _events.asSharedFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            runCatchingCancellable {
                val current = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")
                _uiState.value = AccountUiState.Ready(
                    currentAccount = current,
                    accounts = mergeCurrentAccount(
                        current = current,
                        accounts = sessionRepository.loadAccounts(),
                    ),
                )
            }.onFailure { e ->
                // 异常原文只进日志：UI 上只给中文，排障靠 Logcat
                Logger.w(TAG, "Load accounts failed", e)
                // 会话/账号只读本机 DataStore，没有网络语义，不能套网络文案
                _uiState.value = AccountUiState.Error(
                    message = authoredMessageOrFallback(e.message, "账号加载失败，请重试"),
                    detail = errorDetail(e),
                )
            }
        }
    }

    fun addAccount(
        serverUrl: String,
        username: String,
        password: String,
        displayAlias: String,
    ) {
        val ready = readyState() ?: return
        val normalizedUrl = UrlUtil.normalizeServerUrl(serverUrl)
        val normalizedUsername = username.trim()
        if (normalizedUrl.isBlank() || normalizedUsername.isBlank()) {
            _uiState.value = ready.copy(errorMessage = "请填写服务器地址和用户名")
            return
        }
        if (!UrlUtil.isAbsoluteHttpUrl(normalizedUrl)) {
            _uiState.value = ready.copy(errorMessage = INVALID_SERVER_URL_MESSAGE)
            return
        }
        if (ready.isSubmitting) return

        viewModelScope.launch {
            _uiState.value = ready.copy(isSubmitting = true, errorMessage = null)
            runCatchingCancellable {
                val authenticated = embyRepository.authenticateByName(
                    serverUrl = normalizedUrl,
                    username = normalizedUsername,
                    password = password.takeIf { it.isNotBlank() },
                ).copy(
                    serverUrl = normalizedUrl,
                    username = normalizedUsername,
                    displayAlias = displayAlias.trim(),
                )
                clearAccountCaches()
                sessionRepository.saveSession(authenticated)
                _uiState.value = AccountUiState.Ready(
                    currentAccount = authenticated,
                    accounts = mergeCurrentAccount(
                        current = authenticated,
                        accounts = sessionRepository.loadAccounts(),
                    ),
                )
                _events.tryEmit(AccountEvent.AccountChanged)
            }.onFailure { e ->
                Logger.w(TAG, "Add account failed", e)
                _uiState.value = (readyState() ?: ready).copy(
                    isSubmitting = false,
                    errorMessage = userFacingErrorMessage(
                        e,
                        fallback = "添加账号失败，请重试",
                        unauthorizedMessage = "用户名或密码错误，请重试",
                        notFoundMessage = "服务器地址可能无效，请检查地址",
                    ),
                    errorDetail = errorDetail(e),
                )
            }
        }
    }

    fun switchAccount(account: EmbySession) {
        val ready = readyState() ?: return
        if (ready.isSubmitting || ready.currentAccount?.let(::accountKey) == accountKey(account)) {
            return
        }

        viewModelScope.launch {
            _uiState.value = ready.copy(isSubmitting = true, errorMessage = null)
            runCatchingCancellable {
                clearAccountCaches()
                sessionRepository.saveSession(account)
                _uiState.value = AccountUiState.Ready(
                    currentAccount = account,
                    accounts = mergeCurrentAccount(
                        current = account,
                        accounts = sessionRepository.loadAccounts(),
                    ),
                )
                _events.tryEmit(AccountEvent.AccountChanged)
            }.onFailure { e ->
                Logger.w(TAG, "Switch account failed", e)
                _uiState.value = (readyState() ?: ready).copy(
                    isSubmitting = false,
                    errorMessage = authoredMessageOrFallback(e.message, "切换账号失败，请重试"),
                    errorDetail = errorDetail(e),
                )
            }
        }
    }

    fun updateAccount(
        account: EmbySession,
        serverUrl: String,
        username: String,
        password: String,
        displayAlias: String,
    ) {
        val ready = readyState() ?: return
        if (ready.isSubmitting) return

        val normalizedUrl = UrlUtil.normalizeServerUrl(serverUrl)
        val normalizedUsername = username.trim()
        if (normalizedUrl.isBlank() || normalizedUsername.isBlank()) {
            _uiState.value = ready.copy(errorMessage = "请填写服务器地址和用户名")
            return
        }
        if (!UrlUtil.isAbsoluteHttpUrl(normalizedUrl)) {
            _uiState.value = ready.copy(errorMessage = INVALID_SERVER_URL_MESSAGE)
            return
        }
        val credentialsChanged =
            normalizedUrl != UrlUtil.normalizeServerUrl(account.serverUrl) ||
                normalizedUsername != account.username
        if (credentialsChanged && password.isBlank()) {
            _uiState.value = ready.copy(errorMessage = "修改服务器或用户名需要重新输入密码")
            return
        }
        // 填了密码就是「重新连接」的明示意图：地址与用户名都没改也要拿新 token，
        // 否则会走 account.copy 分支把新密码丢掉，保存后仍是旧会话
        val reauthenticate = credentialsChanged || password.isNotBlank()
        val urlChanged = normalizedUrl != UrlUtil.normalizeServerUrl(account.serverUrl)

        viewModelScope.launch {
            _uiState.value = ready.copy(isSubmitting = true, errorMessage = null)
            runCatchingCancellable {
                val nextAccount = if (reauthenticate) {
                    embyRepository.authenticateByName(
                        serverUrl = normalizedUrl,
                        username = normalizedUsername,
                        password = password,
                    ).copy(
                        serverUrl = normalizedUrl,
                        username = normalizedUsername,
                        displayAlias = displayAlias.trim(),
                    )
                } else {
                    account.copy(
                        serverUrl = normalizedUrl,
                        username = normalizedUsername,
                        displayAlias = displayAlias.trim(),
                    )
                }
                val currentAccount = ready.currentAccount
                val isCurrent = currentAccount != null && accountKey(currentAccount) == accountKey(account)
                if (isCurrent && reauthenticate) {
                    clearAccountCaches()
                }
                // 地址变了就作废旧地址的内网映射：探测缓存按配置地址为 key，
                // 不清会让后续重连/图片链路继续信任上一次探测的地址
                if (urlChanged) {
                    ServerAddressRegistry.remove(UrlUtil.normalizeServerUrl(account.serverUrl))
                }
                sessionRepository.replaceAccount(
                    previous = account,
                    replacement = nextAccount,
                    updateActiveSession = isCurrent,
                )
                _uiState.value = AccountUiState.Ready(
                    currentAccount = if (isCurrent) nextAccount else currentAccount,
                    accounts = replaceAccount(
                        accounts = ready.accounts,
                        oldAccount = account,
                        newAccount = nextAccount,
                    ),
                )
                _events.tryEmit(
                    // 当前账户重新认证成功：必须走 AccountChanged，让首页 reset + 真的重连重载；
                    // 只改别名这类未重新认证的保存仍走 AccountUpdated（仅替换 session）
                    if (isCurrent && reauthenticate) {
                        AccountEvent.AccountChanged
                    } else {
                        AccountEvent.AccountUpdated(
                            account = nextAccount,
                            isCurrent = isCurrent,
                        )
                    },
                )
            }.onFailure { e ->
                Logger.w(TAG, "Update account failed", e)
                _uiState.value = (readyState() ?: ready).copy(
                    isSubmitting = false,
                    errorMessage = userFacingErrorMessage(
                        e,
                        fallback = "保存账号失败，请重试",
                        unauthorizedMessage = "用户名或密码错误，请重试",
                        notFoundMessage = "服务器地址可能无效，请检查地址",
                    ),
                    errorDetail = errorDetail(e),
                )
            }
        }
    }

    fun deleteAccount(account: EmbySession) {
        val ready = readyState() ?: return
        if (ready.isSubmitting) return
        val isCurrent = ready.currentAccount?.let { accountKey(it) == accountKey(account) } == true

        viewModelScope.launch {
            _uiState.value = ready.copy(isSubmitting = true, errorMessage = null)
            runCatchingCancellable {
                if (isCurrent) {
                    clearAccountCaches()
                    sessionRepository.removeAccount(account, clearActiveSession = true)
                    _uiState.value = AccountUiState.LoggedOut(
                        accounts = sessionRepository.loadAccounts(),
                    )
                    _events.tryEmit(AccountEvent.LoggedOut)
                } else {
                    sessionRepository.removeAccount(account)
                    _uiState.value = ready.copy(
                        accounts = ready.accounts.filterNot { accountKey(it) == accountKey(account) },
                        isSubmitting = false,
                    )
                }
            }.onFailure { e ->
                Logger.w(TAG, "Delete account failed", e)
                _uiState.value = (readyState() ?: ready).copy(
                    isSubmitting = false,
                    errorMessage = authoredMessageOrFallback(e.message, "删除账号失败，请重试"),
                    errorDetail = errorDetail(e),
                )
            }
        }
    }

    fun logout() {
        val ready = readyState() ?: return
        if (ready.isSubmitting) return

        viewModelScope.launch {
            _uiState.value = ready.copy(isSubmitting = true, errorMessage = null)
            runCatchingCancellable {
                clearAccountCaches()
                sessionRepository.clearSession()
                _uiState.value = AccountUiState.LoggedOut(
                    accounts = sessionRepository.loadAccounts(),
                )
                _events.tryEmit(AccountEvent.LoggedOut)
            }.onFailure { e ->
                Logger.w(TAG, "Logout failed", e)
                _uiState.value = (readyState() ?: ready).copy(
                    isSubmitting = false,
                    errorMessage = authoredMessageOrFallback(e.message, "退出当前账号失败，请重试"),
                    errorDetail = errorDetail(e),
                )
            }
        }
    }

    fun consumeError() {
        val state = readyState() ?: return
        if (state.errorMessage != null) {
            _uiState.value = state.copy(errorMessage = null)
        }
    }

    private fun readyState(): AccountUiState.Ready? {
        return _uiState.value as? AccountUiState.Ready
    }

    private suspend fun clearAccountCaches() {
        contentCache?.clear()
        imageCacheManager?.clear()
    }

    private companion object {
        const val TAG = "AccountViewModel"

        // 裸主机:端口不是合法 URL，落到网络层只会变成「添加/保存失败」；这里先给地址格式的明确文案
        const val INVALID_SERVER_URL_MESSAGE = "服务器地址需以 http:// 或 https:// 开头"
    }
}

internal fun accountKey(account: EmbySession): String =
    "${UrlUtil.normalizeServerUrl(account.serverUrl)}::${account.userId}"

internal fun mergeCurrentAccount(
    current: EmbySession,
    accounts: List<EmbySession>,
): List<EmbySession> = listOf(current) + accounts.filterNot { accountKey(it) == accountKey(current) }

private fun replaceAccount(
    accounts: List<EmbySession>,
    oldAccount: EmbySession,
    newAccount: EmbySession,
): List<EmbySession> = listOf(newAccount) + accounts.filterNot {
    accountKey(it) == accountKey(oldAccount) || accountKey(it) == accountKey(newAccount)
}
