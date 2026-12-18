/*
 * 创建时间：2026-07-10 00:00:00
 *
 * 账号 ViewModel 测试：验证保存、切换、编辑与退出当前账号的行为。
 */

package com.vplay.android.ui.account

import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.data.cache.ImageCacheManager
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.data.cache.PersistedLibraryViews
import com.vplay.android.test.FakeContentCacheStore
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccountViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        // 地址注册表是进程内单例：用例写过映射后必须清干净，避免跨用例串味
        ServerAddressRegistry.clear()
    }

    @Test
    fun addAccount_withoutScheme_showsAddressErrorWithoutAuthentication() = runTest(testDispatcher) {
        val embyRepository = AccountFakeEmbyRepository()
        val viewModel = AccountViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(
                savedSession = testSession,
                initialAccounts = listOf(testSession),
            ),
        )
        advanceUntilIdle()

        viewModel.addAccount(
            serverUrl = "192.168.1.5:8096",
            username = "user-1",
            password = "secret",
            displayAlias = "",
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as AccountUiState.Ready
        assertEquals("服务器地址需以 http:// 或 https:// 开头", state.errorMessage)
        assertFalse(state.isSubmitting)
        assertEquals(0, embyRepository.authenticateCallCount)
    }

    @Test
    fun editAccount_withoutScheme_showsAddressErrorWithoutAuthentication() = runTest(testDispatcher) {
        val embyRepository = AccountFakeEmbyRepository()
        val viewModel = AccountViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(
                savedSession = testSession,
                initialAccounts = listOf(testSession),
            ),
        )
        advanceUntilIdle()

        viewModel.updateAccount(
            account = testSession,
            serverUrl = "192.168.1.5:8096",
            username = testSession.username,
            password = "secret",
            displayAlias = "",
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as AccountUiState.Ready
        assertEquals("服务器地址需以 http:// 或 https:// 开头", state.errorMessage)
        assertEquals(0, embyRepository.authenticateCallCount)
    }

    @Test
    fun switchAccount_savesSessionAndClearsCaches() = runTest(testDispatcher) {
        val otherAccount = testSession.copy(
            serverUrl = "https://other.example.com/",
            userId = "user-2",
            username = "other",
        )
        val sessionRepository = FakeSessionRepository(
            savedSession = testSession,
            initialAccounts = listOf(testSession, otherAccount),
        )
        val contentCache = FakeContentCacheStore()
        contentCache.put("stale", PersistedLibraryViews(), PersistedLibraryViews.serializer())
        val imageCache = FakeImageCacheManager()
        val viewModel = AccountViewModel(
            embyRepository = AccountFakeEmbyRepository(),
            sessionRepository = sessionRepository,
            contentCache = contentCache,
            imageCacheManager = imageCache,
        )
        advanceUntilIdle()

        viewModel.switchAccount(otherAccount)
        advanceUntilIdle()

        assertEquals(otherAccount, sessionRepository.savedSession)
        assertEquals(otherAccount, (viewModel.uiState.value as AccountUiState.Ready).currentAccount)
        assertEquals(0, contentCache.stats().entryCount)
        assertTrue(imageCache.cleared)
    }

    @Test
    fun switchAccount_cacheClearFails_keepsCurrentSession() = runTest(testDispatcher) {
        val otherAccount = testSession.copy(userId = "user-2", username = "other")
        val sessionRepository = FakeSessionRepository(
            savedSession = testSession,
            initialAccounts = listOf(testSession, otherAccount),
        )
        val contentCache = FakeContentCacheStore().apply {
            clearException = IllegalStateException("cache clear failed")
        }
        val viewModel = AccountViewModel(
            embyRepository = AccountFakeEmbyRepository(),
            sessionRepository = sessionRepository,
            contentCache = contentCache,
        )
        advanceUntilIdle()

        viewModel.switchAccount(otherAccount)
        advanceUntilIdle()

        assertEquals(testSession, sessionRepository.savedSession)
        // 本机缓存/持久化失败没有网络语义：异常 message 不上屏，只给中文兜底
        assertEquals(
            "切换账号失败，请重试",
            (viewModel.uiState.value as AccountUiState.Ready).errorMessage,
        )
    }

    @Test
    fun editAlias_doesNotReauthenticate() = runTest(testDispatcher) {
        val sessionRepository = FakeSessionRepository(
            savedSession = testSession,
            initialAccounts = listOf(testSession),
        )
        val embyRepository = AccountFakeEmbyRepository()
        val viewModel = AccountViewModel(
            embyRepository = embyRepository,
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()

        viewModel.updateAccount(
            account = testSession,
            serverUrl = testSession.serverUrl,
            username = testSession.username,
            password = "",
            displayAlias = "客厅服务器",
        )
        advanceUntilIdle()

        assertEquals(0, embyRepository.authenticateCallCount)
        assertEquals("客厅服务器", sessionRepository.savedAccounts.single().displayAlias)
    }

    @Test
    fun editCredentials_withoutPasswordShowsError() = runTest(testDispatcher) {
        val viewModel = AccountViewModel(
            embyRepository = AccountFakeEmbyRepository(),
            sessionRepository = FakeSessionRepository(
                savedSession = testSession,
                initialAccounts = listOf(testSession),
            ),
        )
        advanceUntilIdle()

        viewModel.updateAccount(
            account = testSession,
            serverUrl = "https://new.example.com",
            username = testSession.username,
            password = "",
            displayAlias = "",
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as AccountUiState.Ready
        assertEquals("修改服务器或用户名需要重新输入密码", state.errorMessage)
        assertFalse(state.isSubmitting)
    }

    @Test
    fun editCredentials_withBlankServerShowsErrorWithoutAuthentication() = runTest(testDispatcher) {
        val embyRepository = AccountFakeEmbyRepository()
        val viewModel = AccountViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(
                savedSession = testSession,
                initialAccounts = listOf(testSession),
            ),
        )
        advanceUntilIdle()

        viewModel.updateAccount(
            account = testSession,
            serverUrl = "   ",
            username = testSession.username,
            password = "secret",
            displayAlias = "",
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as AccountUiState.Ready
        assertEquals("请填写服务器地址和用户名", state.errorMessage)
        assertEquals(0, embyRepository.authenticateCallCount)
    }

    @Test
    fun editCredentials_replacesOldAccountKey() = runTest(testDispatcher) {
        val sessionRepository = FakeSessionRepository(
            savedSession = testSession,
            initialAccounts = listOf(testSession),
        )
        val viewModel = AccountViewModel(
            embyRepository = AccountFakeEmbyRepository(),
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()

        viewModel.updateAccount(
            account = testSession,
            serverUrl = "https://new.example.com",
            username = testSession.username,
            password = "secret",
            displayAlias = "新服务器",
        )
        advanceUntilIdle()

        assertEquals("https://new.example.com", sessionRepository.savedSession?.serverUrl)
        assertEquals(1, sessionRepository.savedAccounts.size)
        assertEquals("https://new.example.com", sessionRepository.savedAccounts.single().serverUrl)
    }

    @Test
    fun editCurrentAccount_withPassword_reauthenticatesAndEmitsAccountChanged() = runTest(testDispatcher) {
        val sessionRepository = FakeSessionRepository(
            savedSession = testSession,
            initialAccounts = listOf(testSession),
        )
        val contentCache = FakeContentCacheStore()
        contentCache.put("stale", PersistedLibraryViews(), PersistedLibraryViews.serializer())
        val embyRepository = AccountFakeEmbyRepository()
        val viewModel = AccountViewModel(
            embyRepository = embyRepository,
            sessionRepository = sessionRepository,
            contentCache = contentCache,
        )
        advanceUntilIdle()
        val events = collectEvents(viewModel)

        // 地址与用户名都没改，只是重输了密码：这就是「重新连接」的意图
        viewModel.updateAccount(
            account = testSession,
            serverUrl = testSession.serverUrl,
            username = testSession.username,
            password = "new-password",
            displayAlias = "",
        )
        advanceUntilIdle()

        assertEquals(1, embyRepository.authenticateCallCount)
        assertEquals("new-password", embyRepository.lastPassword)
        assertEquals("new-token", sessionRepository.savedSession?.accessToken)
        assertEquals("new-token", (viewModel.uiState.value as AccountUiState.Ready).currentAccount?.accessToken)
        // 重新认证成功必须走 AccountChanged：首页据此 reset + 真的重连重载
        assertEquals(listOf<AccountEvent>(AccountEvent.AccountChanged), events)
        assertEquals(0, contentCache.stats().entryCount)
    }

    @Test
    fun editCurrentAccount_withoutPasswordOrCredentialChange_onlyEmitsAccountUpdated() = runTest(testDispatcher) {
        val sessionRepository = FakeSessionRepository(
            savedSession = testSession,
            initialAccounts = listOf(testSession),
        )
        val embyRepository = AccountFakeEmbyRepository()
        val viewModel = AccountViewModel(
            embyRepository = embyRepository,
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()
        val events = collectEvents(viewModel)

        viewModel.updateAccount(
            account = testSession,
            serverUrl = testSession.serverUrl,
            username = testSession.username,
            password = "",
            displayAlias = "客厅服务器",
        )
        advanceUntilIdle()

        assertEquals(0, embyRepository.authenticateCallCount)
        assertEquals("客厅服务器", sessionRepository.savedSession?.displayAlias)
        val event = events.single()
        assertTrue(event is AccountEvent.AccountUpdated)
        assertTrue((event as AccountEvent.AccountUpdated).isCurrent)
        assertEquals(testSession.accessToken, event.account.accessToken)
    }

    @Test
    fun editOtherAccount_emitsAccountUpdatedWithoutTouchingCurrentSession() = runTest(testDispatcher) {
        val otherAccount = testSession.copy(
            serverUrl = "https://other.example.com",
            userId = "user-2",
            username = "other",
        )
        val sessionRepository = FakeSessionRepository(
            savedSession = testSession,
            initialAccounts = listOf(testSession, otherAccount),
        )
        val embyRepository = AccountFakeEmbyRepository()
        val viewModel = AccountViewModel(
            embyRepository = embyRepository,
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()
        val events = collectEvents(viewModel)

        viewModel.updateAccount(
            account = otherAccount,
            serverUrl = otherAccount.serverUrl,
            username = otherAccount.username,
            password = "other-password",
            displayAlias = "备用服务器",
        )
        advanceUntilIdle()

        // 非当前账户：照旧重新认证并改写记录，但当前连接与页面不受影响
        assertEquals(1, embyRepository.authenticateCallCount)
        assertEquals(testSession, sessionRepository.savedSession)
        assertEquals(testSession, (viewModel.uiState.value as AccountUiState.Ready).currentAccount)
        val event = events.single()
        assertTrue(event is AccountEvent.AccountUpdated)
        assertFalse((event as AccountEvent.AccountUpdated).isCurrent)
        assertEquals("备用服务器", event.account.displayAlias)
    }

    @Test
    fun editCurrentAccount_changesServerUrl_clearsOldAddressMapping() = runTest(testDispatcher) {
        val oldUrl = testSession.serverUrl
        ServerAddressRegistry.update(configuredServerUrl = oldUrl, effectiveServerUrl = "http://192.168.1.9:8096")
        val viewModel = AccountViewModel(
            embyRepository = AccountFakeEmbyRepository(),
            sessionRepository = FakeSessionRepository(
                savedSession = testSession,
                initialAccounts = listOf(testSession),
            ),
        )
        advanceUntilIdle()

        viewModel.updateAccount(
            account = testSession,
            serverUrl = "https://new.example.com",
            username = testSession.username,
            password = "secret",
            displayAlias = "",
        )
        advanceUntilIdle()

        // 旧地址的探测映射必须作废，否则重连仍可能打到上次探测出的内网地址
        assertEquals(oldUrl, ServerAddressRegistry.effectiveBaseUrl(oldUrl))
    }

    @Test
    fun logout_preservesSavedAccountsAndClearsCurrentSession() = runTest(testDispatcher) {
        val otherAccount = testSession.copy(userId = "user-2", username = "other")
        val sessionRepository = FakeSessionRepository(
            savedSession = testSession,
            initialAccounts = listOf(testSession, otherAccount),
        )
        val viewModel = AccountViewModel(
            embyRepository = AccountFakeEmbyRepository(),
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()

        viewModel.logout()
        advanceUntilIdle()

        assertNull(sessionRepository.savedSession)
        assertEquals(2, sessionRepository.savedAccounts.size)
        assertTrue((viewModel.uiState.value as AccountUiState.LoggedOut).accounts.isNotEmpty())
    }

    /**
     * 事件是热 SharedFlow（无 replay）：必须在触发动作前完成订阅，
     * 因此用 UnconfinedTestDispatcher 让 collect 立即挂上。
     */
    private fun TestScope.collectEvents(viewModel: AccountViewModel): List<AccountEvent> {
        val events = mutableListOf<AccountEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }
        return events
    }

    private class AccountFakeEmbyRepository : FakeEmbyRepository() {
        var authenticateCallCount = 0
        var lastPassword: String? = null

        override suspend fun authenticateByName(
            serverUrl: String,
            username: String,
            password: String?,
        ): EmbySession {
            authenticateCallCount++
            lastPassword = password
            return testSession.copy(
                serverUrl = serverUrl,
                username = username,
                accessToken = "new-token",
            )
        }
    }

    private class FakeImageCacheManager : ImageCacheManager {
        var cleared = false

        override suspend fun sizeBytes(): Long = 0L

        override suspend fun clear() {
            cleared = true
        }
    }

    private companion object {
        val testSession = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "token",
            userId = "user-1",
            username = "user-1",
        )
    }
}
