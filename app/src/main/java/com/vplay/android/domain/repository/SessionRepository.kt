/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 会话仓储接口契约：管理会话持久化和设备 ID。
 *
 * 设计原则：
 * - 纯 Kotlin 接口，不依赖 Android/DataStore 具体实现
 * - suspend 函数，IO 操作都是异步的
 * - deviceId 由 DeviceIdProvider 生成并持久化，首次调用时创建
 */

package com.vplay.android.domain.repository

import com.vplay.android.domain.model.EmbySession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface SessionRepository {

    /**
     * 保存会话信息
     *
     * @param session 会话信息
     */
    suspend fun saveSession(session: EmbySession)

    /** 保存账号记录但不切换当前活动会话。 */
    suspend fun saveAccount(account: EmbySession)

    /**
     * 原子替换已保存账号；当前账号替换时同步更新活动会话，避免凭据更新出现半提交状态。
     */
    suspend fun replaceAccount(
        previous: EmbySession,
        replacement: EmbySession,
        updateActiveSession: Boolean,
    )

    /**
     * 加载保存的会话信息
     *
     * @return 会话信息，无保存会话时返回 null
     */
    suspend fun loadSession(): EmbySession?

    /** 持续观察当前活动会话变化（切号/重新登录/登出），供长生命周期播放服务同步最新凭据。 */
    fun observeSession(): Flow<EmbySession?> = flowOf(null)

    /**
     * 清除保存的会话信息
     *
     * @param expectedToken 非空时只在当前会话仍是这个 token 时清除：
     *   401 失效处理从比对到落盘之间用户可能已切号，无条件清会踢掉新会话。
     * @return 是否真的清了会话
     */
    suspend fun clearSession(expectedToken: String? = null): Boolean

    /** 删除账号记录；删除当前账号时在同一次持久化提交中清除活动会话。 */
    suspend fun removeAccount(account: EmbySession, clearActiveSession: Boolean = false)

    /**
     * 加载本机保存的账号记录。
     * 旧版本没有账号列表时，返回当前会话作为迁移兼容项。
     */
    suspend fun loadAccounts(): List<EmbySession>

    /**
     * 获取设备 ID（首次调用时生成并持久化）
     *
     * @return 稳定的设备唯一标识符
     */
    suspend fun getDeviceId(): String
}
