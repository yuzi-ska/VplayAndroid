/*
 * 创建时间：2026-06-22 12:00:00
 *
 * 应用依赖注入容器：手动构造并持有所有 Repository 实例。
 *
 * 设计原则：
 * - 纯 Kotlin 实现，不使用依赖注入框架（Hilt/Koin）
 * - 构造顺序：core → data → repository
 * - 延迟初始化：使用 by lazy 避免启动时阻塞
 * - 接口暴露：只暴露 domain 层的 Repository 接口，隐藏实现细节
 *
 * 注意：AppContainer 在 Application onCreate 中初始化，
 *       整个应用生命周期内只有一个实例（单例）。
 */

package com.vplay.android.core.di

import android.content.Context
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.vplay.android.BuildConfig
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.OkHttpFactory
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.data.danmaku.DanmakuSource
import com.vplay.android.data.danmaku.DandanplayDanmakuSource
import com.vplay.android.data.danmaku.DanmakuSourceConfig
import com.vplay.android.data.repository.GitHubReleaseRepository
import com.vplay.android.domain.repository.ReleaseRepository
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.core.util.DeviceIdProvider
import com.vplay.android.data.cache.CoilImageCacheManager
import com.vplay.android.data.cache.ContentCacheStore
import com.vplay.android.data.cache.FileContentCacheStore
import com.vplay.android.data.cache.ImageCacheManager
import com.vplay.android.data.emby.EmbyApi
import com.vplay.android.data.emby.EmbyApiImpl
import com.vplay.android.data.emby.ServerAddressResolver
import com.vplay.android.data.home.DataStoreHomeBadgeStore
import com.vplay.android.data.home.HomeBadgeStore
import com.vplay.android.data.repository.EmbyRepositoryImpl
import com.vplay.android.data.repository.SessionRepositoryImpl
import com.vplay.android.data.session.SessionDataStore
import com.vplay.android.data.settings.DEFAULT_IMAGE_CACHE_LIMIT_BYTES
import com.vplay.android.data.settings.DataStoreSettingsStore
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath

class AppContainer(
    private val applicationContext: Context
) {
    private companion object {
        private const val IMAGE_CROSSFADE_MILLIS = 220
    }

    @Volatile
    private var warmedDeviceId: String? = null

    @Volatile
    private var warmedImageCacheLimitBytes: Long? = null

    /**
     * 启动期异步预热：在 IO 线程提前加载 deviceId 与图片缓存上限，
     * 由 VplayApplication 与 MainActivity Splash 期 await，彻底避免冷启动主线程阻塞。
     */
    suspend fun warmUp() {
        withContext(Dispatchers.IO) {
            if (warmedDeviceId == null) {
                warmedDeviceId = DeviceIdProvider.getOrCreate(applicationContext)
            }
            if (warmedImageCacheLimitBytes == null) {
                warmedImageCacheLimitBytes = settingsStore.imageCacheLimitBytes()
            }
        }
    }

    // 正常冷启动路径均已在 Splash 期通过 warmUp() 异步就绪；兜底分支仅服务不经 Activity 直接起 Service 的极端路径
    private val deviceId: String by lazy {
        warmedDeviceId ?: runBlocking(Dispatchers.IO) { DeviceIdProvider.getOrCreate(applicationContext) }
    }

    val okHttpClient: OkHttpClient by lazy {
        OkHttpFactory.create()
    }

    val settingsStore: SettingsStore by lazy {
        DataStoreSettingsStore(applicationContext)
    }

    // 上限每次写入后动态读取，设置页修改数据缓存上限立即对后续写入生效
    val contentCacheStore: ContentCacheStore by lazy {
        FileContentCacheStore(
            directory = applicationContext.cacheDir.resolve("content_cache"),
            maxBytesProvider = { settingsStore.dataCacheLimitBytes() },
        )
    }

    val imageLoader: ImageLoader by lazy {
        // 图片缓存上限是 DiskCache 构建期参数：warmUp() 已在 IO 线程预取完成，这里零阻塞直读内存值；
        // 极端路径未及预热时退回默认值，避免主线程 runBlocking。修改上限后重启应用生效。
        val imageCacheLimitBytes = warmedImageCacheLimitBytes ?: DEFAULT_IMAGE_CACHE_LIMIT_BYTES
        ImageLoader.Builder(applicationContext)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
            }
            // 内存缓存：二次进入首页命中缓存，避免重复 decode 掉帧
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(applicationContext, 0.25)
                    .build()
            }
            // 磁盘缓存：跨会话复用已下载图片，减少网络请求
            .diskCache {
                DiskCache.Builder()
                    .directory(applicationContext.cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(imageCacheLimitBytes)
                    .build()
            }
            // 图片加载完成淡入，避免硬切突兀
            .crossfade(IMAGE_CROSSFADE_MILLIS)
            .build()
    }

    val imageCacheManager: ImageCacheManager by lazy {
        CoilImageCacheManager(imageLoaderProvider = { imageLoader })
    }

    // 带 token 的请求收到 401 时上报失效 token，VplayApp 比对当前会话后才清会话回登录页；
    // 带 token 是为了让重新登录后到达的旧 401 不会踢掉新会话。
    // replay=1：启动预热可能在 VplayApp 开始收集前就拿到 401，不重放会丢事件；
    // 因此消费完必须调 [consumeAuthExpiryReplay]，否则最后一条失效 token 会永久留在缓存里，
    // Activity 重建时新收集器重放它（服务端复用同一 token 时就是「转屏即掉线」）。
    private val _authExpiryTokens = MutableSharedFlow<String>(
        replay = 1,
        extraBufferCapacity = 8,
    )
    val authExpiryTokens: SharedFlow<String> = _authExpiryTokens.asSharedFlow()

    /**
     * 消费端每处理完一条 401 就调用：清掉重放缓存，避免旧事件跟着 Activity 重建反复投放。
     * shortcut: 同时到达的另一条 401 可能被这次清理丢掉，漏掉的那条会在后续请求再次 401 时重发，
     * 升级时机是出现 401 密集场景下的漏登出。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun consumeAuthExpiryReplay() {
        _authExpiryTokens.resetReplayCache()
    }

    private val embyApi: EmbyApi by lazy {
        EmbyApiImpl(
            okHttpClient = okHttpClient,
            appJson = AppJson,
            deviceId = deviceId,
            appVersion = BuildConfig.VERSION_NAME,
            onAuthExpired = { token -> _authExpiryTokens.tryEmit(token) },
        )
    }

    private val sessionDataStore by lazy {
        SessionDataStore(applicationContext)
    }

    val homeBadgeStore: HomeBadgeStore by lazy {
        DataStoreHomeBadgeStore(applicationContext)
    }

    val embyRepository: EmbyRepository by lazy {
        EmbyRepositoryImpl(
            embyApi = embyApi,
            deviceId = deviceId,
            appVersion = BuildConfig.VERSION_NAME
        )
    }

    val releaseRepository: ReleaseRepository by lazy { GitHubReleaseRepository(okHttpClient, applicationContext) }

    val danmakuSource: DanmakuSource by lazy {
        val client = OkHttpFactory.createDanmaku(okHttpClient)
        DanmakuSource { request ->
            val service = settingsStore.danmakuService()
            val config = DanmakuSourceConfig.from(service.baseUrl, token = service.token)
            DandanplayDanmakuSource(client, config).load(request)
        }
    }

    // 应用级后台域：内网直连探测等"进程生命周期"任务，不随任何页面取消
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serverAddressRefreshLock = Any()
    private var serverAddressRefreshJob: Job? = null

    val serverAddressResolver: ServerAddressResolver by lazy {
        ServerAddressResolver(embyApi = embyApi)
    }

    val sessionRepository: SessionRepository by lazy {
        SessionRepositoryImpl(
            context = applicationContext,
            sessionDataStore = sessionDataStore,
            deviceIdProvider = DeviceIdProvider,
            // 登录/加号/切号后台探测内网地址；登出/删当前号清空映射。
            // fire-and-forget：探测最长几秒，不能阻塞登录导航
            onSessionActivated = ::scheduleServerAddressRefresh,
            onSessionCleared = {
                synchronized(serverAddressRefreshLock) {
                    serverAddressRefreshJob?.cancel()
                    serverAddressRefreshJob = null
                    // 直接清理避免登出回调第一次触发 serverAddressResolver lazy 时阻塞调用线程。
                    ServerAddressRegistry.clear()
                }
            },
        )
    }

    /** 启动预热与网络变化时调用：对当前已保存会话重跑内网探测 */
    fun refreshServerAddressAsync() {
        scheduleServerAddressRefresh(session = null)
    }

    /**
     * 在启动协程前捕获代数，避免排队中的旧任务在登出后才开始并重新获得有效代数。
     * resolver 的 lazy 初始化留在 IO 协程内，网络回调线程只做轻量的代数与任务切换。
     */
    private fun scheduleServerAddressRefresh(session: EmbySession?) {
        val token: Long
        val job: Job
        synchronized(serverAddressRefreshLock) {
            serverAddressRefreshJob?.cancel()
            token = ServerAddressRegistry.beginRefresh(session?.serverUrl)
            job = appScope.launch {
                try {
                    val activeSession = session ?: sessionRepository.loadSession()
                    if (activeSession == null) {
                        ServerAddressRegistry.clearIfCurrent(token)
                    } else {
                        serverAddressResolver.refresh(activeSession, token)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w("AppContainer", "Server address refresh failed", e)
                }
            }
            serverAddressRefreshJob = job
        }
        job.invokeOnCompletion {
            synchronized(serverAddressRefreshLock) {
                if (serverAddressRefreshJob === job) {
                    serverAddressRefreshJob = null
                }
            }
        }
    }
}
