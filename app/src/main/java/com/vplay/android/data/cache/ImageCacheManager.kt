/*
 * 创建时间：2026-07-03 16:30:00
 *
 * 图片缓存管理：包装 Coil ImageLoader 的缓存统计与清除，供设置页使用。
 *
 * 为什么包一层接口：
 * - SettingsViewModel 依赖接口即可 JVM 单测，不必构造真实 ImageLoader
 * - Coil DiskCache 的 size/clear 是磁盘操作，统一在 IO 线程执行
 */

package com.vplay.android.data.cache

import coil3.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface ImageCacheManager {
    suspend fun sizeBytes(): Long
    suspend fun clear()
}

class CoilImageCacheManager(
    // lazy 供给：AppContainer 里 imageLoader 是 by lazy，避免设置页构造时提前初始化图片管线
    private val imageLoaderProvider: () -> ImageLoader,
) : ImageCacheManager {

    override suspend fun sizeBytes(): Long = withContext(Dispatchers.IO) {
        imageLoaderProvider().diskCache?.size ?: 0L
    }

    override suspend fun clear() {
        val imageLoader = imageLoaderProvider()
        imageLoader.memoryCache?.clear()
        withContext(Dispatchers.IO) {
            imageLoader.diskCache?.clear()
        }
    }
}
