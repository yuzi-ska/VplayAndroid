/*
 * 创建时间：2026-07-26 22:00:00
 *
 * 内网地址解析域主文件：对齐官方 Emby 客户端的 LocalAddress 自动直连。
 *
 * 探测流程（refresh）：
 * 1. 先移除旧映射——探测请求必须走配置地址，不依赖可能已失效的内网映射（网络切换后自愈）
 * 2. GET /System/Info（认证）取 LocalAddress/LocalAddresses 与服务器 Id；无候选或与配置地址同源则结束
 * 3. 依次短超时 GET {LocalAddress}/System/Info/Public（免认证）比对 Id，直到找到同一台服务器
 *
 * 全程静默：成功/失败只打技术日志；失败即回退配置地址，不打扰用户。
 * 持久化的 session.serverUrl 永不改写（账号身份与缓存快照绑定它），映射只存在于进程内。
 */

package com.vplay.android.data.emby

import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.EmbyAuth
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.core.util.UrlUtil
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.domain.model.EmbySession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class ServerAddressResolver(
    private val embyApi: EmbyApi,
) {

    // 单飞：预热、登录、网络回调可能同时触发，串行执行避免探测互相覆盖
    private val refreshMutex = Mutex()

    suspend fun refresh(
        session: EmbySession,
        token: Long = ServerAddressRegistry.beginRefresh(session.serverUrl),
    ) {
        refreshMutex.withLock {
            val configured = UrlUtil.normalizeServerUrl(session.serverUrl)
            // 任务可能在登出/切号后才从队列启动；旧代数不得再发请求或写回映射。
            if (!ServerAddressRegistry.removeIfCurrent(token, configured)) return@withLock

            runCatchingCancellable {
                if (!ServerAddressRegistry.isCurrent(token)) return@runCatchingCancellable
                val systemInfo = embyApi.getSystemInfo(
                    EmbyAuth(serverUrl = configured, accessToken = session.accessToken),
                )
                val serverId = systemInfo.Id?.trim().orEmpty()
                val localAddresses = systemInfo.localAddresses()
                    .map(UrlUtil::normalizeServerUrl)
                    .filter(String::isNotEmpty)
                    .distinct()
                if (serverId.isEmpty() || localAddresses.isEmpty()) {
                    Logger.i(TAG, "No usable LocalAddress from server, stay on configured address")
                    return@runCatchingCancellable
                }

                for (localAddress in localAddresses) {
                    if (isSameOrigin(configured, localAddress)) {
                        Logger.i(TAG, "Configured address already local, no mapping needed")
                        return@runCatchingCancellable
                    }

                    // HTTPS 配置地址不能降级到明文 HTTP：后续 API/播放请求会携带会话凭据。
                    if (isHttpsDowngrade(configured, localAddress)) {
                        Logger.w(TAG, "Rejecting HTTP LocalAddress for HTTPS configured server")
                        continue
                    }

                    if (!ServerAddressRegistry.isCurrent(token)) return@runCatchingCancellable

                    // Id 一致才切换：防止内网候选地址被其他设备/服务占用时把凭据请求发错主机。
                    // 单个候选不可达时继续尝试服务端返回的后续地址。
                    val probe = runCatchingCancellable {
                        embyApi.probePublicSystemInfo(localAddress)
                    }.getOrNull()
                    if (!ServerAddressRegistry.isCurrent(token)) return@runCatchingCancellable
                    if (probe?.Id?.trim() == serverId &&
                        ServerAddressRegistry.updateIfCurrent(token, configured, localAddress)
                    ) {
                        Logger.i(TAG, "LAN direct enabled: $configured -> $localAddress")
                        return@runCatchingCancellable
                    }
                }
                Logger.i(TAG, "LAN probes did not find a matching server, stay on configured address")
            }.onFailure { e ->
                // 不在内网/服务器不可达都是常态：静默回退配置地址，仅留技术日志
                Logger.i(TAG, "LAN probe failed, stay on configured address: ${e.message}")
            }
        }
    }

    /** 登出/删除当前账号时清空全部映射 */
    fun invalidate() {
        ServerAddressRegistry.clear()
    }

    private fun isHttpsDowngrade(configured: String, candidate: String): Boolean {
        val configuredUrl = configured.toHttpUrlOrNull() ?: return false
        val candidateUrl = candidate.toHttpUrlOrNull() ?: return false
        return configuredUrl.scheme == "https" && candidateUrl.scheme != "https"
    }

    private fun isSameOrigin(left: String, right: String): Boolean {
        val a = left.toHttpUrlOrNull() ?: return false
        val b = right.toHttpUrlOrNull() ?: return false
        return a.scheme == b.scheme && a.host == b.host && a.port == b.port
    }

    private companion object {
        private const val TAG = "ServerAddressResolver"
    }
}
