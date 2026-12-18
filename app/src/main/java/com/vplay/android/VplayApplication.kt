/*
 * 创建时间：2026-06-22 12:00:00
 *
 * Vplay Application 类：应用入口，初始化全局依赖。
 *
 * 职责：
 * - 构造并持有 AppContainer 实例
 * - Application 生命周期管理
 *
 * 注意：AppContainer 使用 by lazy 延迟初始化，
 *       避免 onCreate 中执行耗时操作阻塞启动。
 */

package com.vplay.android

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import com.vplay.android.core.di.AppContainer
import com.vplay.android.core.log.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class VplayApplication : Application() {

    lateinit var container: AppContainer

    override fun onCreate() {
        super.onCreate()

        container = AppContainer(applicationContext)

        // 启动预热：会话 DataStore、imageLoader（内部读设置 DataStore）、embyRepository（内部触发 deviceId DataStore）。
        // 提前在 IO 线程跑完，缩短 Splash keepOnScreen 等待与首张图/首请求主线程阻塞。
        // 整体套 runCatching：预热只是提速，DataStore IO 故障（磁盘满/文件损坏）绝不能崩进程，
        // lazy 属性首次访问失败会在真正使用时重试，仍有恢复机会。
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                container.warmUp()
                container.sessionRepository.loadSession()
                container.imageLoader
                container.embyRepository
            }.onFailure { e ->
                Logger.w(TAG, "Startup warmup failed, lazy init will retry on first use", e)
            }
            // 预热末尾探测内网直连（依赖上面已就绪的 embyRepository/deviceId），
            // 内部自带 runCatching，失败静默回退配置地址
            container.refreshServerAddressAsync()
        }

        registerNetworkChangeProbe()
    }

    /**
     * 网络变化（WiFi↔蜂窝/回家连上内网）时重探内网地址：
     * 回家 → 探测成功切内网直连；离家 → 探测失败自动回退配置地址，不会卡死在失效内网地址上。
     * Application 生命周期内常驻，不注销。
     */
    private fun registerNetworkChangeProbe() {
        runCatching {
            val connectivityManager = getSystemService(ConnectivityManager::class.java) ?: return
            connectivityManager.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        container.refreshServerAddressAsync()
                    }
                },
            )
        }.onFailure { e ->
            // 个别 ROM 会对回调注册限流抛异常：内网直连退化为仅启动/登录时探测，不影响主功能
            Logger.w(TAG, "Register network callback failed, LAN probe on network change disabled", e)
        }
    }

    private companion object {
        private const val TAG = "VplayApplication"
    }
}
