/*
 * 创建时间：2026-06-22 12:00:00
 *
 * SessionRepository 实现：会话持久化与设备 ID 管理。
 *
 * 设计原则：
 * - 构造注入 SessionDataStore、DeviceIdProvider 和 Context
 * - saveSession/loadSession/clearSession 直接委托给 SessionDataStore
 * - getDeviceId 委托给 DeviceIdProvider.getOrCreate()
 * - Application Context：使用 applicationContext 避免内存泄漏
 */

package com.vplay.android.data.repository

import android.content.Context
import com.vplay.android.core.util.DeviceIdProvider
import com.vplay.android.data.session.SessionDataStore
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.repository.SessionRepository
import kotlinx.coroutines.flow.Flow

class SessionRepositoryImpl(
    private val context: Context,
    private val sessionDataStore: SessionDataStore,
    private val deviceIdProvider: DeviceIdProvider,
    // 会话激活/清除回调：登录、加号、切号全部经 saveSession，登出/删当前号经 clearSession，
    // 是内网直连探测（ServerAddressResolver）的统一触发咽喉；由 AppContainer 注入，UI 层无感知
    private val onSessionActivated: (EmbySession) -> Unit = {},
    private val onSessionCleared: () -> Unit = {},
) : SessionRepository {

    override suspend fun saveSession(session: EmbySession) {
        sessionDataStore.saveSession(session)
        onSessionActivated(session)
    }

    override suspend fun saveAccount(account: EmbySession) {
        sessionDataStore.saveAccount(account)
    }

    override suspend fun replaceAccount(
        previous: EmbySession,
        replacement: EmbySession,
        updateActiveSession: Boolean,
    ) {
        sessionDataStore.replaceAccount(previous, replacement, updateActiveSession)
        // 编辑账号可能改了服务器地址：激活替换会话时同样要重探内网直连
        if (updateActiveSession) {
            onSessionActivated(replacement)
        }
    }

    override suspend fun loadSession(): EmbySession? {
        return sessionDataStore.loadSession()
    }

    override fun observeSession(): Flow<EmbySession?> {
        return sessionDataStore.observeSession()
    }

    override suspend fun clearSession(expectedToken: String?): Boolean {
        val cleared = sessionDataStore.clearSession(expectedToken)
        // 条件不满足（用户已切号）时没清会话，也就不能触发清除回调去丢掉新会话的内网映射
        if (cleared) {
            onSessionCleared()
        }
        return cleared
    }

    override suspend fun removeAccount(account: EmbySession, clearActiveSession: Boolean) {
        sessionDataStore.removeAccount(account, clearActiveSession)
        if (clearActiveSession) {
            onSessionCleared()
        }
    }

    override suspend fun loadAccounts(): List<EmbySession> {
        return sessionDataStore.loadAccounts()
    }

    override suspend fun getDeviceId(): String {
        return deviceIdProvider.getOrCreate(context.applicationContext)
    }
}
