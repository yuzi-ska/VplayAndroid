/*
 * 创建时间：2026-06-26 10:00:00
 *
 * LoginViewModel 测试：启动鉴权已前置到 MainActivity，这里只覆盖手动登录流程。
 */

package com.vplay.android.ui.login

import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {

    @Test
    fun login_protocolFailure_showsRecoveryMessage_withoutSavingAccount() = runTest(testDispatcher) {
        val sessionRepository = FakeSessionRepository()
        val viewModel = LoginViewModel(object : FakeEmbyRepository() {
            override suspend fun authenticateByName(serverUrl: String, username: String, password: String?): EmbySession {
                throw java.net.ProtocolException("synthetic redirect rejection")
            }
        }, sessionRepository)
        viewModel.login("https://example", "user", "password")
        advanceUntilIdle()
        assertEquals(LoginUiState.Error(messageRes = com.vplay.android.R.string.login_server_protocol_failed), viewModel.uiState.value)
        assertNull(sessionRepository.savedSessionValue)
    }

    @Test
    fun login_wrongCredentials_showsCredentialMessageInsteadOfRawHttp() = runTest(testDispatcher) {
        val viewModel = LoginViewModel(object : FakeEmbyRepository() {
            override suspend fun authenticateByName(serverUrl: String, username: String, password: String?): EmbySession {
                throw com.vplay.android.core.network.EmbyHttpException("/Users/AuthenticateByName", 401)
            }
        }, FakeSessionRepository())

        viewModel.login("https://example", "user", "wrong-password")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is LoginUiState.Error)
        // 中文原因 + 状态码；服务端原文（HTTP request failed: …）不上屏
        assertEquals("用户名或密码错误，请重试（HTTP 401）", (state as LoginUiState.Error).message)
    }

    @Test
    fun login_withoutScheme_showsAddressMessageWithoutAuthentication() = runTest(testDispatcher) {
        val embyRepository = LoginFakeEmbyRepository(session = testSession)
        val viewModel = LoginViewModel(embyRepository, FakeSessionRepository())

        viewModel.login(serverUrl = "192.168.1.5:8096", username = "user-1", password = "password")
        advanceUntilIdle()

        // 裸主机:端口不是合法 URL：不发请求，直接给地址格式文案，不落成「登录失败」
        assertEquals(0, embyRepository.authenticateCallCount)
        assertEquals(
            LoginUiState.Error(messageRes = com.vplay.android.R.string.login_invalid_server_url),
            viewModel.uiState.value,
        )
    }

    @Test
    fun login_withHttpScheme_stillAttemptsPlainTextLogin() = runTest(testDispatcher) {
        val embyRepository = LoginFakeEmbyRepository(session = testSession)
        val viewModel = LoginViewModel(embyRepository, FakeSessionRepository())

        viewModel.login(serverUrl = "http://192.168.1.5:8096", username = "user-1", password = "password")
        advanceUntilIdle()

        // 明文 http 允许尝试（风险由 UI 明示），不能被地址校验误拦
        assertEquals(1, embyRepository.authenticateCallCount)
        assertEquals("http://192.168.1.5:8096", embyRepository.serverUrl)
        assertEquals(LoginUiState.Success, viewModel.uiState.value)
    }

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun login_withValidCredentials_savesSessionAndEntersSuccess() = runTest(testDispatcher) {
        val embyRepository = LoginFakeEmbyRepository(session = testSession)
        val sessionRepository = FakeSessionRepository()
        val viewModel = LoginViewModel(
            embyRepository = embyRepository,
            sessionRepository = sessionRepository,
        )

        viewModel.login(
            serverUrl = " https://emby.example.com ",
            username = " user-1 ",
            password = "",
        )
        advanceUntilIdle()

        assertEquals(LoginUiState.Success, viewModel.uiState.value)
        assertEquals(testSession, sessionRepository.savedSessionValue)
        assertTrue(sessionRepository.savedAccounts.contains(testSession))
        assertEquals("https://emby.example.com", embyRepository.serverUrl)
        assertEquals("user-1", embyRepository.username)
        assertNull(embyRepository.password)
    }

    @Test
    fun login_withBlankRequiredFields_entersErrorWithoutAuthentication() = runTest(testDispatcher) {
        val embyRepository = LoginFakeEmbyRepository(session = testSession)
        val viewModel = LoginViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(),
        )

        viewModel.login(
            serverUrl = " ",
            username = "user-1",
            password = "password",
        )

        assertEquals(0, embyRepository.authenticateCallCount)
        assertEquals(
            LoginUiState.Error(messageRes = com.vplay.android.R.string.login_required_fields),
            viewModel.uiState.value,
        )
    }

    @Test
    fun init_loadsSavedAccountsForQuickPick() = runTest(testDispatcher) {
        val accountA = EmbySession(
            serverUrl = "https://a.example.com",
            accessToken = "token-a",
            userId = "user-a",
            username = "alice",
        )
        val accountB = EmbySession(
            serverUrl = "https://b.example.com",
            accessToken = "token-b",
            userId = "user-b",
            username = "bob",
            displayAlias = "客厅",
        )
        val viewModel = LoginViewModel(
            embyRepository = LoginFakeEmbyRepository(session = testSession),
            sessionRepository = FakeSessionRepository(initialAccounts = listOf(accountA, accountB)),
        )

        advanceUntilIdle()

        assertEquals(listOf(accountA, accountB), viewModel.savedAccounts.value)
    }

    @Test
    fun removeSavedAccount_success_removesFromStateAndRepository() = runTest(testDispatcher) {
        val accountA = savedAccountOn("a")
        val accountB = savedAccountOn("b")
        val sessionRepository = FakeSessionRepository(initialAccounts = listOf(accountA, accountB))
        val viewModel = LoginViewModel(
            embyRepository = LoginFakeEmbyRepository(session = testSession),
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()
        assertEquals(listOf(accountA, accountB), viewModel.savedAccounts.value)

        viewModel.removeSavedAccount(accountA)
        advanceUntilIdle()

        assertEquals(listOf(accountB), viewModel.savedAccounts.value)
        assertEquals(listOf(accountB), sessionRepository.savedAccounts)
    }

    @Test
    fun removeSavedAccount_lastAccount_emptiesQuickPickList() = runTest(testDispatcher) {
        val onlyAccount = savedAccountOn("only")
        val sessionRepository = FakeSessionRepository(initialAccounts = listOf(onlyAccount))
        val viewModel = LoginViewModel(
            embyRepository = LoginFakeEmbyRepository(session = testSession),
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()

        viewModel.removeSavedAccount(onlyAccount)
        advanceUntilIdle()

        assertEquals(emptyList<EmbySession>(), viewModel.savedAccounts.value)
        assertTrue(sessionRepository.savedAccounts.isEmpty())
    }

    @Test
    fun removeSavedAccount_failure_keepsListForManualLogin() = runTest(testDispatcher) {
        val account = savedAccountOn("broken")
        // FakeSessionRepository 没有删除失败注入口，这里用接口委托补一个只让 removeAccount 抛错的替身
        val sessionRepository = object : SessionRepository by FakeSessionRepository(
            initialAccounts = listOf(account),
        ) {
            override suspend fun removeAccount(account: EmbySession, clearActiveSession: Boolean) {
                throw java.io.IOException("synthetic remove failure")
            }
        }
        val viewModel = LoginViewModel(
            embyRepository = LoginFakeEmbyRepository(session = testSession),
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()

        viewModel.removeSavedAccount(account)
        advanceUntilIdle()

        assertEquals(listOf(account), viewModel.savedAccounts.value)
        // 删除失败必须给用户可见反馈，而不是静默无反应
        assertEquals("删除失败，请重试", viewModel.savedAccountsError.value)
    }

    @Test
    fun clearError_resetsFailedLoginState() = runTest(testDispatcher) {
        val viewModel = LoginViewModel(
            embyRepository = LoginFakeEmbyRepository(session = testSession),
            sessionRepository = FakeSessionRepository(),
        )

        viewModel.login(serverUrl = " ", username = "user-1", password = "password")
        assertTrue(viewModel.uiState.value is LoginUiState.Error)

        viewModel.clearError()

        assertEquals(LoginUiState.Idle, viewModel.uiState.value)
    }

    private fun savedAccountOn(host: String): EmbySession = EmbySession(
        serverUrl = "https://$host.example.com",
        accessToken = "token-$host",
        userId = "user-$host",
        username = "user-$host",
    )

    private class LoginFakeEmbyRepository(
        private val session: EmbySession,
    ) : FakeEmbyRepository() {
        var authenticateCallCount = 0
            private set
        var serverUrl: String? = null
            private set
        var username: String? = null
            private set
        var password: String? = null
            private set

        override suspend fun authenticateByName(
            serverUrl: String,
            username: String,
            password: String?,
        ): EmbySession {
            authenticateCallCount++
            this.serverUrl = serverUrl
            this.username = username
            this.password = password
            return session
        }
    }

    private companion object {
        val testSession = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "token",
            userId = "user-1",
        )
    }
}
