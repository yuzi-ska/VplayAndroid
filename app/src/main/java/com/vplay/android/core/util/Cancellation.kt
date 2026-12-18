/*
 * 创建时间：2026-07-26 12:00:00
 *
 * 协程取消安全的异常捕获工具。
 */

package com.vplay.android.core.util

import kotlin.coroutines.cancellation.CancellationException

/**
 * 捕获业务异常但放行协程取消。
 *
 * CancellationException 必须向上传播：若被当成普通失败吞掉，页面切换时
 * 旧请求的"失败"会覆盖新页面状态（如快速切季时空列表覆盖已加载剧集）。
 * 只捕获 Exception；Error（OOM 等）继续崩溃暴露，与原双 catch 行为一致。
 */
suspend inline fun <T> runCatchingCancellable(crossinline block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
