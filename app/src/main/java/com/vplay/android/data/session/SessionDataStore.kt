/*
 * 创建时间：2026-06-22 12:00:00
 *
 * 会话数据存储：使用 Preferences DataStore 持久化 EmbySession。
 *
 * 设计原则：
 * - 单一 DataStore 实例：顶层扩展属性 Context.sessionDataStore
 * - 字段完整性：三个字段（serverUrl、accessToken、userId）都存在才返回会话
 * - Flow 观察：可选 observeSession() 给 UI 层订阅会话变化
 * - 线程安全：DataStore 内部确保 IO 操作在后台线程
 */

package com.vplay.android.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.core.util.UrlUtil
import com.vplay.android.domain.model.EmbySession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

private val Context.sessionDataStore: DataStore<Preferences> by preferencesDataStore(name = "vplay_session")

/**
 * 条件清会话的判定：expectedToken 为空表示无条件清（登出/删号）；
 * 非空时必须等于落盘里的 access_token —— 401 失效处理从比对到落盘之间用户可能已切号，
 * 无条件清会把刚登录的新会话清掉并把人踢回登录页。
 */
internal fun shouldClearSession(expectedToken: String?, storedToken: String?): Boolean =
    expectedToken == null || expectedToken == storedToken

class SessionDataStore(
    private val context: Context,
    private val tokenProtector: SessionTokenProtector = AndroidKeystoreTokenProtector.default(),
) {
    // preferencesDataStore 委托本身是进程级单例，这里只做一次转发，不必每个方法各写一遍
    private val dataStore: DataStore<Preferences>
        get() = context.sessionDataStore

    private object PreferencesKeys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val ACCESS_TOKEN = stringPreferencesKey("access_token")
        val USER_ID = stringPreferencesKey("user_id")
        val USERNAME = stringPreferencesKey("username")
        val DISPLAY_ALIAS = stringPreferencesKey("display_alias")
        val ACCOUNTS_JSON = stringPreferencesKey("accounts_json")
    }

    @Serializable
    private data class PersistedAccount(
        val serverUrl: String = "",
        val accessToken: String = "",
        val userId: String = "",
        val username: String = "",
        val displayAlias: String = "",
    )

    suspend fun saveSession(session: EmbySession) {
        val normalized = session.normalized()
        dataStore.edit { preferences ->
            val accounts = preferences.readAccounts()
            preferences.writeCurrentSession(normalized)
            preferences[PreferencesKeys.ACCOUNTS_JSON] = encodeAccounts(upsertAccount(accounts, normalized))
        }
    }

    suspend fun saveAccount(account: EmbySession) {
        val normalized = account.normalized()
        dataStore.edit { preferences ->
            val accounts = preferences.readAccounts()
            preferences[PreferencesKeys.ACCOUNTS_JSON] = encodeAccounts(upsertAccount(accounts, normalized))
        }
    }

    suspend fun replaceAccount(
        previous: EmbySession,
        replacement: EmbySession,
        updateActiveSession: Boolean,
    ) {
        val normalizedPrevious = previous.normalized()
        val normalizedReplacement = replacement.normalized()
        dataStore.edit { preferences ->
            val accounts = preferences.readAccounts()
                .filterNot { it.accountKey() == normalizedPrevious.accountKey() }
            preferences[PreferencesKeys.ACCOUNTS_JSON] = encodeAccounts(
                upsertAccount(accounts, normalizedReplacement),
            )
            if (updateActiveSession) {
                preferences.writeCurrentSession(normalizedReplacement)
            }
        }
    }

    suspend fun loadSession(): EmbySession? {
        val preferences = dataStore.data.firstOrNull() ?: return null

        return preferences.readCurrentSession()
    }

    suspend fun loadAccounts(): List<EmbySession> {
        val preferences = dataStore.data.firstOrNull() ?: return emptyList()
        val accounts = preferences.readAccounts()
        if (preferences[PreferencesKeys.ACCOUNTS_JSON].isNullOrBlank() && accounts.isNotEmpty()) {
            dataStore.edit { mutablePreferences ->
                mutablePreferences[PreferencesKeys.ACCOUNTS_JSON] = encodeAccounts(accounts)
            }
        }
        return accounts
    }

    /**
     * 清除当前会话；[expectedToken] 非空时只在该 token 仍是当前会话的 token 时才生效。
     * 比对与落盘必须在同一次 [androidx.datastore.preferences.core.edit] 内完成：
     * 先 loadSession 比对再 clearSession 的 check-then-act 会在用户恰好切号时把新会话清掉。
     * @return 是否真的清了会话
     */
    suspend fun clearSession(expectedToken: String? = null): Boolean {
        var cleared = false
        dataStore.edit { preferences ->
            // edit 遇到并发写会重跑整个块，所以每轮都重新赋值（累积写法会留下上一轮的结果）
            // 落盘 token 已加密（随机 IV），比对前必须先解密，否则 401 失效校验恒不匹配
            val storedToken = preferences[PreferencesKeys.ACCESS_TOKEN]?.let(tokenProtector::unprotect)
            cleared = shouldClearSession(expectedToken, storedToken)
            if (cleared) {
                preferences.clearCurrentSession()
            }
        }
        return cleared
    }

    suspend fun removeAccount(account: EmbySession, clearActiveSession: Boolean) {
        val targetKey = account.accountKey()
        dataStore.edit { preferences ->
            val accounts = preferences.readAccounts()
            preferences[PreferencesKeys.ACCOUNTS_JSON] = encodeAccounts(
                accounts.filterNot { it.accountKey() == targetKey },
            )
            if (clearActiveSession) {
                preferences.clearCurrentSession()
            }
        }
    }

    fun observeSession(): Flow<EmbySession?> {
        return dataStore.data.map { preferences ->
            preferences.readCurrentSession()
        }
    }

    private fun Preferences.readCurrentSession(): EmbySession? {
        val serverUrl = this[PreferencesKeys.SERVER_URL] ?: return null
        val storedToken = this[PreferencesKeys.ACCESS_TOKEN] ?: return null
        val accessToken = tokenProtector.unprotect(storedToken)
        if (accessToken.isBlank()) return null
        val userId = this[PreferencesKeys.USER_ID] ?: return null
        return EmbySession(
            serverUrl = serverUrl,
            accessToken = accessToken,
            userId = userId,
            username = this[PreferencesKeys.USERNAME].orEmpty(),
            displayAlias = this[PreferencesKeys.DISPLAY_ALIAS].orEmpty(),
        )
    }

    private fun Preferences.readAccounts(): List<EmbySession> {
        val raw = this[PreferencesKeys.ACCOUNTS_JSON]
        if (!raw.isNullOrBlank()) {
            val persisted = runCatching {
                AppJson.decodeFromString<List<PersistedAccount>>(raw)
            }.getOrDefault(emptyList())
            val decoded = persisted.map { it.toDomain() }.filter { it.accessToken.isNotBlank() }
            if (decoded.isNotEmpty()) {
                return decoded
            }
        }
        return readCurrentSession()?.let(::listOf).orEmpty()
    }

    private fun MutablePreferences.writeCurrentSession(session: EmbySession) {
        this[PreferencesKeys.SERVER_URL] = session.serverUrl
        this[PreferencesKeys.ACCESS_TOKEN] = tokenProtector.protect(session.accessToken)
        this[PreferencesKeys.USER_ID] = session.userId
        this[PreferencesKeys.USERNAME] = session.username
        this[PreferencesKeys.DISPLAY_ALIAS] = session.displayAlias
    }

    private fun MutablePreferences.clearCurrentSession() {
        remove(PreferencesKeys.SERVER_URL)
        remove(PreferencesKeys.ACCESS_TOKEN)
        remove(PreferencesKeys.USER_ID)
        remove(PreferencesKeys.USERNAME)
        remove(PreferencesKeys.DISPLAY_ALIAS)
    }

    private fun EmbySession.normalized(): EmbySession = copy(
        serverUrl = UrlUtil.normalizeServerUrl(serverUrl),
        username = username.trim(),
        displayAlias = displayAlias.trim(),
    )

    private fun EmbySession.accountKey(): String =
        "${UrlUtil.normalizeServerUrl(serverUrl)}::$userId"

    private fun upsertAccount(
        accounts: List<EmbySession>,
        account: EmbySession,
    ): List<EmbySession> = listOf(account) + accounts.filterNot { it.accountKey() == account.accountKey() }

    private fun encodeAccounts(accounts: List<EmbySession>): String =
        AppJson.encodeToString(accounts.map { it.toPersisted() })

    private fun EmbySession.toPersisted(): PersistedAccount = PersistedAccount(
        serverUrl = UrlUtil.normalizeServerUrl(serverUrl),
        accessToken = tokenProtector.protect(accessToken),
        userId = userId,
        username = username,
        displayAlias = displayAlias,
    )

    private fun PersistedAccount.toDomain(): EmbySession = EmbySession(
        serverUrl = UrlUtil.normalizeServerUrl(serverUrl),
        accessToken = tokenProtector.unprotect(accessToken),
        userId = userId,
        username = username,
        displayAlias = displayAlias,
    )
}
