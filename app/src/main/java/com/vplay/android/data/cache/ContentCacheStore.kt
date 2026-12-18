/*
 * 创建时间：2026-07-02 15:40:00
 *
 * 内容缓存存储：所有业务数据快照（首页/媒体库/详情/收藏）的统一读写与淘汰单点。
 *
 * 为什么用文件而不是 DataStore：
 * - 快照单条可达百 KB 级，DataStore Preferences 是全量单文件读写，per-key 独立文件避免放大
 * - 放 cacheDir 下，系统磁盘紧张时可整体回收，与"缓存可丢弃"语义一致
 *
 * key 规则："<业务域>:<参数摘要>"（如 "home:snapshot"、"library:items:<viewId>"）。
 * 文件名 = URL-safe Base64(key)，可逆、无路径特殊字符。
 * 淘汰：写入后按字节上限做 LRU（lastModified 最旧先删）；get 命中会 touch 更新时间。
 * 损坏容错：JSON 解析失败或读失败 → 删除该条返回 null，不向上抛（缓存缺失是合法态）。
 */

package com.vplay.android.data.cache

import com.vplay.android.core.serialization.AppJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

data class CacheStats(
    val sizeBytes: Long,
    val entryCount: Int,
)

interface ContentCacheStore {
    suspend fun <T> get(key: String, serializer: KSerializer<T>): T?
    suspend fun <T> put(key: String, value: T, serializer: KSerializer<T>)
    suspend fun remove(key: String)
    suspend fun clear()
    suspend fun stats(): CacheStats
}

/** ViewModel 默认参数用的空实现：永不命中、写入丢弃，测试不关心缓存时零干扰 */
object NoOpContentCacheStore : ContentCacheStore {
    override suspend fun <T> get(key: String, serializer: KSerializer<T>): T? = null
    override suspend fun <T> put(key: String, value: T, serializer: KSerializer<T>) = Unit
    override suspend fun remove(key: String) = Unit
    override suspend fun clear() = Unit
    override suspend fun stats(): CacheStats = CacheStats(sizeBytes = 0L, entryCount = 0)
}

class FileContentCacheStore(
    private val directory: File,
    // 上限每次写入后读取，设置页改上限立即对后续写入生效，不需要重建实例
    private val maxBytesProvider: suspend () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
) : ContentCacheStore {

    // 写串行化：同 key 并发写共享临时文件会互相覆盖/误删（首页各分区快照并发落盘是常态路径）；
    // 写频率低（每次页面加载数次），全局串行的代价可忽略
    private val writeMutex = Mutex()

    override suspend fun <T> get(key: String, serializer: KSerializer<T>): T? = withContext(Dispatchers.IO) {
        val file = fileForKey(key)
        if (!file.isFile) {
            return@withContext null
        }
        val decoded = runCatching {
            AppJson.json.decodeFromString(serializer, file.readText(Charsets.UTF_8))
        }.getOrNull()
        if (decoded == null) {
            // 损坏条目当场清除，避免每次读取都重复失败
            file.delete()
            return@withContext null
        }
        // LRU touch：命中即视为最新
        file.setLastModified(clock())
        decoded
    }

    override suspend fun <T> put(key: String, value: T, serializer: KSerializer<T>) {
        withContext(Dispatchers.IO) {
            writeMutex.withLock {
                directory.mkdirs()
                val maxBytes = maxBytesProvider()
                val bytes = AppJson.json.encodeToString(serializer, value).toByteArray(Charsets.UTF_8)
                // 单条超过上限时写进去会被 enforceLimit 立即删掉，还会连带淘汰其他缓存：
                // 直接放弃这次写入，让旧快照和其他业务快照都活下来
                if (maxBytes > 0L && bytes.size > maxBytes) {
                    return@withLock
                }
                val target = fileForKey(key)
                val temp = File(directory, target.name + TMP_SUFFIX)
                try {
                    temp.writeBytes(bytes)
                    // 原子替换：进程被杀不会留下半截 JSON；Windows（单测环境）ATOMIC_MOVE
                    // 可能不支持替换语义，降级为普通 REPLACE_EXISTING
                    try {
                        Files.move(
                            temp.toPath(),
                            target.toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    } catch (e: AtomicMoveNotSupportedException) {
                        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } finally {
                    // 失败残留的临时文件立即清理，不进 LRU 统计
                    if (temp.exists()) {
                        temp.delete()
                    }
                }
                // 写失败（IOException）向上抛给调用方的 fire-and-forget catch 记日志，不静默
                target.setLastModified(clock())
                enforceLimit(maxBytes)
            }
        }
    }

    override suspend fun remove(key: String) {
        withContext(Dispatchers.IO) {
            fileForKey(key).delete()
        }
    }

    override suspend fun clear() {
        withContext(Dispatchers.IO) {
            writeMutex.withLock {
                cacheFiles().forEach { it.delete() }
            }
        }
    }

    override suspend fun stats(): CacheStats = withContext(Dispatchers.IO) {
        val files = cacheFiles()
        CacheStats(
            sizeBytes = files.sumOf { it.length() },
            entryCount = files.size,
        )
    }

    private fun enforceLimit(maxBytes: Long) {
        if (maxBytes <= 0L) {
            return
        }
        val files = cacheFiles().sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        // 超限从最旧条目开始整条删除，直到回到上限内
        for (file in files) {
            if (total <= maxBytes) {
                break
            }
            val length = file.length()
            if (file.delete()) {
                total -= length
            }
        }
    }

    private fun cacheFiles(): List<File> =
        directory.listFiles { file -> file.isFile && !file.name.endsWith(TMP_SUFFIX) }
            ?.toList()
            ?: emptyList()

    private fun fileForKey(key: String): File {
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(key.toByteArray(Charsets.UTF_8))
        return File(directory, encoded)
    }

    private companion object {
        private const val TMP_SUFFIX = ".tmp"
    }
}

// region 缓存 key 单点定义：业务域前缀集中在这里，防止各 ViewModel 自造格式

object ContentCacheKeys {
    const val HOME_SNAPSHOT = "home:snapshot"
    const val LIBRARY_VIEWS = "library:views"
    const val FAVORITES_SNAPSHOT = "favorites:snapshot"

    fun libraryItems(viewId: String): String = "library:items:$viewId"

    fun detail(itemId: String): String = "detail:$itemId"
}

// endregion
