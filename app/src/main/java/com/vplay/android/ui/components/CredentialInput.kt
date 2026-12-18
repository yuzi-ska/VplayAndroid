/*
 * 创建时间：2026-11-07 23:00:00
 *
 * 凭据输入的键盘契约：密码/用户名框必须告诉输入法「这是密码」，否则 IME 按普通文本处理
 * （自动纠错、首字母大写、候选学习都会处理凭据）。
 *
 * 为什么两个字段一起给：Compose 1.11.3 里 KeyboardType.Password 只把 inputType 设成 129，
 * autoCorrectEnabled 默认为 true 会再 `|= 0x8000`(AUTO_CORRECT)——只加 keyboardType 等于
 * 「密码变体 + 自动纠错」。Compose internal 的 KeyboardOptions.SecureTextField 就是这两项，
 * app 侧叫不到，只能照抄。IME_FLAG_NO_PERSONALIZED_LEARNING 在 Compose 无通道，不做。
 */

package com.vplay.android.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

/**
 * 密码框：密码变体 + 关自动纠错。
 * 自动填充/密码管理器的语义（ContentType.Password）在 Compose 1.11.3 只能通过
 * `Modifier.contentType(...)` 给，KeyboardOptions 没有该参数。
 */
internal val PasswordKeyboardOptions = KeyboardOptions(
    keyboardType = KeyboardType.Password,
    autoCorrectEnabled = false,
)

/** 用户名框：关自动纠错与首字母大写，避免 IME 把账号改写掉 */
internal val UsernameKeyboardOptions = KeyboardOptions(
    autoCorrectEnabled = false,
)

/** 服务器地址框：保留 Uri 键盘（输入 http(s):// 需要 / 与 .），同样关自动纠错 */
internal val ServerUrlKeyboardOptions = KeyboardOptions(
    keyboardType = KeyboardType.Uri,
    autoCorrectEnabled = false,
)

/** 明文 http 连接：密码与令牌会明文传输，必须在 UI 上明示而不是藏起来 */
internal fun isPlainHttpServerUrl(serverUrl: String): Boolean =
    serverUrl.trim().startsWith("http://", ignoreCase = true)

/** 服务器地址展示：保留协议，http 项额外标记「明文」 */
internal fun serverUrlDisplayLabel(serverUrl: String): String {
    val trimmed = serverUrl.trim().trimEnd('/').ifBlank { serverUrl }
    return if (isPlainHttpServerUrl(serverUrl)) "$trimmed（明文）" else trimmed
}

/** 登录页与添加账号表单共用的明文告警；非 http 时什么都不渲染 */
@Composable
internal fun PlainHttpWarning(serverUrl: String, modifier: Modifier = Modifier) {
    if (!isPlainHttpServerUrl(serverUrl)) return
    Text(
        text = "不安全连接：密码与令牌将以明文传输，建议改用 https",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = modifier,
    )
}
