/*
 * 创建时间：2026-07-26 22:00:00
 *
 * 服务器生效地址注册表：配置地址 → 内网直连地址的进程内运行时映射。
 *
 * 持久化的 session.serverUrl（账号身份与缓存快照的 key）永不改写；
 * 本注册表只在请求构建时做地址替换，探测失败/网络离开内网即移除映射回退配置地址。
 * 与 PlaybackSessionRegistry 同款进程内注册表模式。
 */

package com.vplay.android.core.network

import com.vplay.android.core.util.UrlUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object ServerAddressRegistry {

    private val lock = Any()
    private val mappings = mutableMapOf<String, String>()
    private var generation = 0L
    private val _mappingVersion = MutableStateFlow(0L)

    /** 映射变化版本：图片等已组合 URL 的 Compose 链路用它触发重新取当前生效地址。 */
    val mappingVersion: StateFlow<Long> = _mappingVersion.asStateFlow()

    /** 跳转只信任原 origin 或已验证的配置/内网地址对；HTTPS 凭据永不降级。 */
    internal fun isTrustedRedirect(from: HttpUrl, to: HttpUrl, configuredServerUrl: String? = null): Boolean {
        if (from.scheme == "https" && to.scheme != "https") return false
        fun sameOrigin(left: HttpUrl, right: HttpUrl) =
            left.scheme == right.scheme && left.host == right.host && left.port == right.port
        if (sameOrigin(from, to)) return true
        val configuredIdentity = configuredServerUrl?.let(UrlUtil::normalizeServerUrl)
        return synchronized(lock) {
            mappings.any { (configured, effective) ->
                if (configuredIdentity != null && configured != configuredIdentity) return@any false
                val configuredUrl = configured.toHttpUrlOrNull() ?: return@any false
                val effectiveUrl = effective.toHttpUrlOrNull() ?: return@any false
                (sameOrigin(from, configuredUrl) && sameOrigin(to, effectiveUrl)) ||
                    (sameOrigin(from, effectiveUrl) && sameOrigin(to, configuredUrl))
            }
        }
    }

    /** 请求构建时调用：有已验证的内网映射则返回内网地址，否则原样返回（归一化） */
    fun effectiveBaseUrl(configuredServerUrl: String): String {
        val normalized = UrlUtil.normalizeServerUrl(configuredServerUrl)
        return synchronized(lock) { mappings[normalized] ?: normalized }
    }

    /** 探测通过（Id 校验一致）后写入映射；两个地址均按归一化形态存取 */
    fun update(configuredServerUrl: String, effectiveServerUrl: String) {
        val configured = UrlUtil.normalizeServerUrl(configuredServerUrl)
        val effective = UrlUtil.normalizeServerUrl(effectiveServerUrl)
        synchronized(lock) {
            if (mappings[configured] != effective) {
                mappings[configured] = effective
                bumpVersionLocked()
            }
        }
    }

    /** 开始一次探测并返回代数；后续清理会让旧代数的结果失效。 */
    fun beginRefresh(configuredServerUrl: String? = null): Long {
        synchronized(lock) {
            generation += 1
            configuredServerUrl?.let { configured ->
                if (mappings.remove(UrlUtil.normalizeServerUrl(configured)) != null) {
                    bumpVersionLocked()
                }
            }
            return generation
        }
    }

    /** 仅供探测器在发起请求前确认任务仍属于当前会话。 */
    fun isCurrent(token: Long): Boolean = synchronized(lock) { token == generation }

    /** 在同一锁内完成代数校验和写入，避免登出清理后旧请求写回映射。 */
    fun updateIfCurrent(
        token: Long,
        configuredServerUrl: String,
        effectiveServerUrl: String,
    ): Boolean {
        val configured = UrlUtil.normalizeServerUrl(configuredServerUrl)
        val effective = UrlUtil.normalizeServerUrl(effectiveServerUrl)
        synchronized(lock) {
            if (token != generation) return false
            if (mappings[configured] != effective) {
                mappings[configured] = effective
                bumpVersionLocked()
            }
            return true
        }
    }

    /** 在当前探测任务仍有效时移除本会话旧映射。 */
    fun removeIfCurrent(token: Long, configuredServerUrl: String): Boolean {
        synchronized(lock) {
            if (token != generation) return false
            if (mappings.remove(UrlUtil.normalizeServerUrl(configuredServerUrl)) != null) {
                bumpVersionLocked()
            }
            return true
        }
    }

    /** 无活动会话时，仅清理仍属于当前任务的映射。 */
    fun clearIfCurrent(token: Long): Boolean {
        synchronized(lock) {
            if (token != generation) return false
            if (mappings.isNotEmpty()) {
                mappings.clear()
                bumpVersionLocked()
            }
            return true
        }
    }

    /** 探测失败/地址同源无需映射时移除，回退配置地址 */
    fun remove(configuredServerUrl: String) {
        synchronized(lock) {
            if (mappings.remove(UrlUtil.normalizeServerUrl(configuredServerUrl)) != null) {
                bumpVersionLocked()
            }
        }
    }

    /**
     * 把按配置地址构建好的完整 URL 重写到生效地址（无映射时原样返回）。
     * 供图片等"URL 已拼好再发请求"的链路使用：缓存 key 保留配置地址版本，
     * 只有实际网络请求走内网，地址切换不作废已有图片缓存。
     */
    fun rebaseUrl(url: String, configuredServerUrl: String): String {
        val configured = UrlUtil.normalizeServerUrl(configuredServerUrl)
        return synchronized(lock) {
            val effective = mappings[configured] ?: return@synchronized url
            if (url.startsWith("$configured/")) {
                effective + url.removePrefix(configured)
            } else {
                url
            }
        }
    }

    /** 登出/删除当前账号时的卫生性清理 */
    fun clear() {
        synchronized(lock) {
            generation += 1
            if (mappings.isNotEmpty()) {
                mappings.clear()
                bumpVersionLocked()
            }
        }
    }

    private fun bumpVersionLocked() {
        _mappingVersion.value += 1
    }
}
