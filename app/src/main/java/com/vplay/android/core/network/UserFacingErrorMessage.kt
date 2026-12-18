/*
 * 创建时间：2026-11-05 12:00:00
 *
 * 面向用户的错误文案：Emby 请求的异常 message 常是 "HTTP request failed: <path> (status 500)"
 * 这类技术细节，不直接上 UI；统一成「中文原因 + 原始 HTTP 状态码 + 可选动作提示」。
 * 状态码是排障主信息，中文原因只是辅助说明；传输层异常本身没有状态码，只给类别提示。
 * 未知异常只保留代码自写的中文业务提示（如「未登录，请先登录」），
 * 框架/英文原文（如 "Network error"）一律换成中文兜底，不做二次翻译。
 *
 * 原文本文件不上屏，排障靠调用方用 Logger.w 记录原始异常来补偿。
 */

package com.vplay.android.core.network

import kotlinx.serialization.SerializationException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * @param fallback 无更具体类别时的中文兜底（如「加载失败，请重试」）
 * @param unauthorizedMessage 401 的原因：登录/加号流程是凭据错误，已登录请求是会话失效
 * @param notFoundMessage 404 的原因：列表是内容不存在，登录/加号是服务器地址可能不对
 */
fun userFacingErrorMessage(
    error: Throwable,
    fallback: String,
    unauthorizedMessage: String = "登录已失效，请重新登录",
    notFoundMessage: String = "内容不存在或已被删除",
): String = when (error) {
    is EmbyHttpException -> when {
        // 原始状态码永远带在文案里：服务端日志/排障工单可以直接对上
        error.statusCode == 401 -> "$unauthorizedMessage（HTTP 401）"
        error.statusCode == 403 -> "服务器拒绝访问，请稍后重试（HTTP 403）"
        error.statusCode == 404 -> "$notFoundMessage（HTTP 404）"
        error.statusCode in 500..599 -> "服务器开小差了，请稍后重试（HTTP ${error.statusCode}）"
        error.statusCode == 429 -> "请求过于频繁，请稍后重试（HTTP 429）"
        else -> "$fallback（HTTP ${error.statusCode}）"
    }
    // 具体 IO 子类必须排在 IOException 之前
    is SocketTimeoutException -> "连接超时，请检查网络后重试"
    is UnknownHostException, is ConnectException -> "无法连接服务器，请检查网络或服务器地址"
    is SSLException -> "安全连接失败，请检查服务器证书"
    is SerializationException -> "服务器返回数据异常，请稍后重试"
    is IOException -> "网络连接失败，请检查网络后重试"
    // 未登录等业务前置条件由代码自带中文说明，原样展示
    else -> authoredMessageOrFallback(error.message, fallback)
}

/**
 * 只透传代码自写的中文提示，其余一律换成 [fallback]，英文/框架原文不上屏。
 * 本机持久化这类没有网络语义的路径直接复用它，不要硬套 [userFacingErrorMessage]：
 * 那里会把 IOException 说成「网络连接失败」，而磁盘写失败跟网络无关。
 */
internal fun authoredMessageOrFallback(message: String?, fallback: String): String =
    message?.takeIf { text -> text.any { it in '\u4E00'..'\u9FFF' } } ?: fallback

/**
 * 「查看详细」弹窗展示的原始报错：排障要能看到服务端/框架到底返回了什么，
 * 但不许混进面向用户的主文案；也绝不能带着凭据离开进程——这个弹窗支持长按复制，
 * 所以整段先过 [redactSecrets]，再截到固定上限（解码异常的 message 常内嵌整段响应体）。
 */
fun errorDetail(error: Throwable): String =
    redactSecrets(rawErrorDetail(error)).take(MAX_ERROR_DETAIL_LENGTH)

/**
 * 异常类型名是给用户看的诊断信息，不能是 R8 后的 `c` / `f9.c`：
 * 已知类型给稳定名字，其余退回 simpleName（app 自定义异常由
 * app/proguard-rules.pro 的 `-keepnames class * extends java.lang.Throwable` 保住真名）。
 */
private fun readableErrorType(error: Throwable): String = when (error) {
    is EmbyHttpException -> "EmbyHttpException"
    else -> error.javaClass.simpleName.ifBlank { error.javaClass.name }
}

private fun rawErrorDetail(error: Throwable): String = when (error) {
    is EmbyHttpException -> buildString {
        append("HTTP ").append(error.statusCode).append(' ').append(error.path)
        append("\n响应体：").append(error.bodySummary ?: "<空>")
        append("\n异常：").append(readableErrorType(error))
        error.message?.takeIf { it.isNotBlank() }?.let { append("：").append(it) }
    }
    else -> buildString {
        append(readableErrorType(error))
        error.message?.takeIf { it.isNotBlank() }?.let { append("：").append(it) }
        error.cause?.takeIf { it !== error }?.let { cause ->
            append("\n原因：").append(readableErrorType(cause))
            cause.message?.takeIf { it.isNotBlank() }?.let { append("：").append(it) }
        }
    }
}

private const val MAX_ERROR_DETAIL_LENGTH = 2_000
