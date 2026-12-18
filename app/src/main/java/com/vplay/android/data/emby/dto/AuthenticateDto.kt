/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 认证 DTO：用户登录请求和响应。
 *
 * 字段策略：
 * - 全部 nullable，默认 null
 * - PascalCase 属性名，与服务端一致（无需 @SerialName）
 * - 忽略未知字段（由 AppJson 配置）
 */

package com.vplay.android.data.emby.dto

import kotlinx.serialization.Serializable

@Serializable
data class AuthenticateUserByNameDto(
    val Username: String? = null,
    val Pw: String? = null
)

@Serializable
data class AuthenticateByNameResultDto(
    val AccessToken: String? = null,
    val User: UserDto? = null
) {
    @Serializable
    data class UserDto(
        val Id: String? = null,
        val Name: String? = null
    )
}

/**
 * GET /System/Info（认证）：内网直连探测取 LocalAddress 与服务器 Id。
 * Emby 4.8 前是单数 LocalAddress 字符串，4.8 起同时出现复数 LocalAddresses 数组，两种形态都兼容。
 */
@Serializable
data class SystemInfoDto(
    val Id: String? = null,
    val LocalAddress: String? = null,
    val LocalAddresses: List<String>? = null
) {
    /** 兼容旧单数字段并保留全部候选，探测失败时可以继续尝试后续内网地址。 */
    fun localAddresses(): List<String> = buildList {
        LocalAddress?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
        LocalAddresses.orEmpty()
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .forEach(::add)
    }.distinct()

    /** 首选内网地址：保留旧调用方取第一个候选的语义。 */
    fun preferredLocalAddress(): String? =
        localAddresses().firstOrNull()
}

/** GET /System/Info/Public（免认证）：内网可达性探测只比对 Id（4.8.10 实测未认证时地址数组为空） */
@Serializable
data class PublicSystemInfoDto(
    val Id: String? = null
)
