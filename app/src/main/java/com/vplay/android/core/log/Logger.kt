/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 简单日志门面：封装 android.util.Log，便于后续替换实现（如 Timber、文件日志等）。
 *
 * Debug 构建：打印所有日志；Release 构建：仅打印 ERROR/WARN 或完全禁用（当前配置）。
 * 标签约定：调用者传入 tag，通常使用类名简写。
 *
 * 脱敏：日志是唯一离开进程的诊断通道，而异常的 message 常内嵌响应体
 * （kotlinx 解码异常带 "JSON input"，Media3 的 cause 常带完整播放 URL），
 * 所以出口统一过 [redactSecrets]，调用点不需要各自判断。
 */

package com.vplay.android.core.log

import android.util.Log
import com.vplay.android.BuildConfig
import com.vplay.android.core.network.redactSecrets

object Logger {

    private const val DEFAULT_TAG = "Vplay"

    fun d(tag: String, message: String, throwable: Throwable? = null) {
        if (isDebugEnabled()) Log.d(tag, formatLogMessage(message, throwable))
    }

    fun i(tag: String, message: String, throwable: Throwable? = null) {
        if (isDebugEnabled()) Log.i(tag, formatLogMessage(message, throwable))
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        Log.w(tag, formatLogMessage(message, throwable))
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        Log.e(tag, formatLogMessage(message, throwable))
    }

    fun d(message: String, throwable: Throwable? = null) = d(DEFAULT_TAG, message, throwable)
    fun i(message: String, throwable: Throwable? = null) = i(DEFAULT_TAG, message, throwable)
    fun w(message: String, throwable: Throwable? = null) = w(DEFAULT_TAG, message, throwable)
    fun e(message: String, throwable: Throwable? = null) = e(DEFAULT_TAG, message, throwable)

    private fun isDebugEnabled(): Boolean = BuildConfig.DEBUG
}

/**
 * 日志出口的唯一格式化点：message + 完整 cause 链（类名/方法/行号/行号数），整段先脱敏。
 * 栈骨架保留，只有敏感值被打码；不依赖 android.util.Log，JVM 单测可直接断言。
 */
internal fun formatLogMessage(message: String, throwable: Throwable?): String {
    val builder = StringBuilder(message)
    if (throwable != null) {
        // cause 链可能是环（异常自己 cause 自己），用已见集合兜住
        val seen = mutableSetOf<Throwable>()
        var current: Throwable? = throwable
        while (current != null && seen.add(current)) {
            val isCause = current !== throwable
            builder.append(if (isCause) "\nCaused by: " else "\n")
            builder.append(current.javaClass.name)
            current.message?.takeIf { it.isNotBlank() }?.let { builder.append(": ").append(it) }
            current.stackTrace.forEach { frame -> builder.append("\n\tat ").append(frame) }
            current = current.cause
        }
    }
    return redactSecrets(builder.toString())
}
