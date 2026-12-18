/*
 * 创建时间：2026-06-24 12:00:00
 *
 * MediaController 生命周期管理：连接 PlaybackService 并提供状态观察。
 *
 * 设计原则：
 * - 生命周期感知：跟随 Composable lifecycle 自动 connect/disconnect
 * - 单一职责：只负责 MediaController 的连接管理，不处理播放控制逻辑
 * - 状态暴露：将 Controller 作为 State 暴露，UI 层直接使用
 *
 * 关键实现：
 * - onDispose 时释放 Controller 防止内存泄漏
 * - SessionToken 从 ComponentName 构建，用于绑定 MediaSessionService
 */

package com.vplay.android.playback

import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.vplay.android.core.log.Logger
import kotlinx.coroutines.CancellationException

private const val TAG = "PlaybackConnection"

class PlaybackConnection(
    private val context: Context,
    private val serviceClass: Class<*>
) {
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val _controller = mutableStateOf<MediaController?>(null)
    val controller: State<MediaController?> = derivedStateOf { _controller.value }
    private val _error = mutableStateOf<Exception?>(null)
    val error: State<Exception?> = _error

    fun connect() {
        if (_controller.value != null) {
            return
        }

        // 重入守卫：上一次 connect 的 future 还在途时，先释放再覆盖。
        // 直接覆盖会丢掉旧 future 的唯一句柄，绑定中的 MediaController 无法再释放而泄漏
        controllerFuture?.let { previousFuture ->
            controllerFuture = null
            MediaController.releaseFuture(previousFuture)
        }

        _error.value = null
        val future = try {
            val sessionToken = SessionToken(context, ComponentName(context, serviceClass))
            MediaController.Builder(context, sessionToken)
                .setListener(object : MediaController.Listener {
                    override fun onDisconnected(controller: MediaController) {
                        if (_controller.value !== controller) return
                        _controller.value = null
                        _error.value = IllegalStateException("Playback service disconnected")
                        val previous = controllerFuture
                        controllerFuture = null
                        previous?.let { MediaController.releaseFuture(it) }
                    }
                }).buildAsync()
        } catch (e: Exception) {
            Logger.e(TAG, "MediaController connect failed", e)
            _error.value = e
            return
        }
        // 句柄先落字段再挂监听：buildAsync() 内联失败时监听器同步执行，
        // 若字段还没赋值，失败回调的身份比对会扑空
        controllerFuture = future
        future.addListener(
            {
                try {
                    val controller = future.get()
                    if (controllerFuture === future) {
                        _controller.value = controller
                    } else {
                        MediaController.releaseFuture(future)
                    }
                } catch (e: CancellationException) {
                    // 主动释放已清空句柄；仍是当前连接的取消需要给用户重试入口。
                    if (controllerFuture === future) {
                        controllerFuture = null
                        _error.value = e
                        MediaController.releaseFuture(future)
                    }
                } catch (e: Exception) {
                    // 服务绑定失败（Service 未注册、进程回收等）不能让异常冒泡崩溃；
                    // 按 media3 约定释放失败的 future，controller 保持 null，UI 可重试连接。
                    // 句柄可能已被重入的 connect() 换成新 future，只有仍是自己时才清空，
                    // 否则会抹掉新 future 的引用让 disconnect 无从释放
                    Logger.e(TAG, "MediaController build failed", e)
                    if (controllerFuture === future) {
                        controllerFuture = null
                        _error.value = e
                    }
                    MediaController.releaseFuture(future)
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    fun disconnect() {
        _controller.value = null
        _error.value = null
        controllerFuture?.let { future ->
            controllerFuture = null
            MediaController.releaseFuture(future)
        }
        _controller.value = null
    }
}

@Composable
fun rememberPlaybackConnection(
    serviceClass: Class<*>,
    context: Context = LocalContext.current
): PlaybackConnection {
    val connection = remember(context, serviceClass) { PlaybackConnection(context, serviceClass) }

    DisposableEffect(connection) {
        connection.connect()
        onDispose {
            connection.disconnect()
        }
    }

    return connection
}
