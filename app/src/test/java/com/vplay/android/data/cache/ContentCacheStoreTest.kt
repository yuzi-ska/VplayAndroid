/*
 * 创建时间：2026-07-02 16:00:00
 *
 * FileContentCacheStore 测试：真实文件读写 + 真实 JSON 序列化，覆盖往返、LRU 淘汰、损坏容错、清除。
 */

package com.vplay.android.data.cache

import com.vplay.android.data.emby.dto.BaseItemDto
import com.vplay.android.data.emby.toDomain
import java.io.File
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ContentCacheStoreTest {

    @Test
    fun seriesPosterTag_survivesDtoAndSnapshotAndIsOptionalInOlderSnapshots() {
        val dto = BaseItemDto(Id = "episode", SeriesId = "series", SeasonId = "season", SeriesPrimaryImageTag = "poster")
        val item = dto.toDomain().toPersisted()
        val encoded = Json.encodeToString(PersistedBaseItem.serializer(), item)
        val restored = Json.decodeFromString(PersistedBaseItem.serializer(), encoded).toDomain()
        assertEquals("poster", restored.seriesPrimaryImageTag)
        assertEquals("series", restored.seriesId)
        assertEquals("season", restored.seasonId)
        val legacy = Json.decodeFromString(PersistedBaseItem.serializer(), """{"id":"episode"}""")
        assertNull(legacy.toDomain().seriesPrimaryImageTag)
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    // 递增时钟：保证 LRU 排序不受文件系统时间精度影响
    private var nowMillis = 1_000_000L
    private val clock: () -> Long = {
        nowMillis += 1_000L
        nowMillis
    }

    private var maxBytes = Long.MAX_VALUE

    private fun createStore(directory: File = tempFolder.newFolder("cache")): FileContentCacheStore {
        return FileContentCacheStore(
            directory = directory,
            maxBytesProvider = { maxBytes },
            clock = clock,
        )
    }

    private fun snapshot(vararg itemIds: String): PersistedFavoritesSnapshot {
        return PersistedFavoritesSnapshot(
            items = itemIds.map { id ->
                PersistedBaseItem(
                    id = id,
                    name = "Item $id",
                    type = "Movie",
                    productionYear = 2024,
                    imageTags = mapOf("Primary" to "tag-$id"),
                    userData = PersistedUserItemData(playbackPositionTicks = 123L, isFavorite = true),
                )
            },
        )
    }

    @Test
    fun putThenGet_roundTripsFullSnapshot() = runTest {
        val store = createStore()
        val original = snapshot("a", "b")

        store.put(ContentCacheKeys.FAVORITES_SNAPSHOT, original, PersistedFavoritesSnapshot.serializer())
        val loaded = store.get(ContentCacheKeys.FAVORITES_SNAPSHOT, PersistedFavoritesSnapshot.serializer())

        assertEquals(original, loaded)
        // 嵌套字段完整往返，不是只比对象引用
        assertEquals("tag-a", loaded!!.items[0].imageTags["Primary"])
        assertEquals(true, loaded.items[1].userData?.isFavorite)
    }

    @Test
    fun get_missingKey_returnsNull() = runTest {
        val store = createStore()
        assertNull(store.get("home:snapshot", PersistedHomeSnapshot.serializer()))
    }

    @Test
    fun get_corruptedJson_returnsNullAndDeletesEntry() = runTest {
        val directory = tempFolder.newFolder("cache")
        val store = createStore(directory)
        val key = ContentCacheKeys.detail("item-1")
        store.put(key, snapshot("x"), PersistedFavoritesSnapshot.serializer())

        // 直接破坏磁盘文件模拟半截写入/位翻转
        val fileName = Base64.getUrlEncoder().withoutPadding().encodeToString(key.toByteArray(Charsets.UTF_8))
        File(directory, fileName).writeText("{ not valid json", Charsets.UTF_8)

        assertNull(store.get(key, PersistedFavoritesSnapshot.serializer()))
        assertFalse(File(directory, fileName).exists())
        assertEquals(0, store.stats().entryCount)
    }

    @Test
    fun put_overLimit_evictsOldestFirst() = runTest {
        val store = createStore()
        val bulky = snapshot("a", "b", "c", "d", "e")

        store.put("key:old", bulky, PersistedFavoritesSnapshot.serializer())
        store.put("key:mid", bulky, PersistedFavoritesSnapshot.serializer())
        val singleEntryBytes = store.stats().sizeBytes / 2

        // 上限只够放两条，第三条写入应淘汰最旧的 key:old
        maxBytes = singleEntryBytes * 2 + 1
        store.put("key:new", bulky, PersistedFavoritesSnapshot.serializer())

        assertNull(store.get("key:old", PersistedFavoritesSnapshot.serializer()))
        assertEquals(bulky, store.get("key:mid", PersistedFavoritesSnapshot.serializer()))
        assertEquals(bulky, store.get("key:new", PersistedFavoritesSnapshot.serializer()))
        assertEquals(2, store.stats().entryCount)
    }

    @Test
    fun get_touchesEntry_soRecentlyReadSurvivesEviction() = runTest {
        val store = createStore()
        val bulky = snapshot("a", "b", "c", "d", "e")

        store.put("key:first", bulky, PersistedFavoritesSnapshot.serializer())
        store.put("key:second", bulky, PersistedFavoritesSnapshot.serializer())
        val singleEntryBytes = store.stats().sizeBytes / 2

        // 读 first 把它 touch 成最新，随后淘汰应轮到 second
        store.get("key:first", PersistedFavoritesSnapshot.serializer())
        maxBytes = singleEntryBytes * 2 + 1
        store.put("key:third", bulky, PersistedFavoritesSnapshot.serializer())

        assertEquals(bulky, store.get("key:first", PersistedFavoritesSnapshot.serializer()))
        assertNull(store.get("key:second", PersistedFavoritesSnapshot.serializer()))
        assertEquals(bulky, store.get("key:third", PersistedFavoritesSnapshot.serializer()))
    }

    @Test
    fun put_entryLargerThanLimit_skipsWriteWithoutEvictingOthers() = runTest {
        val store = createStore()
        val small = snapshot("a")
        store.put("key:small", small, PersistedFavoritesSnapshot.serializer())
        val singleEntryBytes = store.stats().sizeBytes

        // 上限刚够放过一个小条目：超大条目写进去只会被 enforceLimit 删掉，还会连带清空目录
        maxBytes = singleEntryBytes + 1
        store.put("key:big", snapshot("b", "c", "d", "e", "f"), PersistedFavoritesSnapshot.serializer())

        assertNull(store.get("key:big", PersistedFavoritesSnapshot.serializer()))
        assertEquals(small, store.get("key:small", PersistedFavoritesSnapshot.serializer()))
        assertEquals(1, store.stats().entryCount)
    }

    @Test
    fun clear_removesEverything() = runTest {
        val store = createStore()
        store.put(ContentCacheKeys.HOME_SNAPSHOT, PersistedHomeSnapshot(), PersistedHomeSnapshot.serializer())
        store.put(ContentCacheKeys.LIBRARY_VIEWS, PersistedLibraryViews(), PersistedLibraryViews.serializer())
        assertTrue(store.stats().entryCount == 2)

        store.clear()

        assertEquals(CacheStats(sizeBytes = 0L, entryCount = 0), store.stats())
        assertNull(store.get(ContentCacheKeys.HOME_SNAPSHOT, PersistedHomeSnapshot.serializer()))
    }

    @Test
    fun remove_deletesSingleEntryOnly() = runTest {
        val store = createStore()
        store.put("key:a", snapshot("a"), PersistedFavoritesSnapshot.serializer())
        store.put("key:b", snapshot("b"), PersistedFavoritesSnapshot.serializer())

        store.remove("key:a")

        assertNull(store.get("key:a", PersistedFavoritesSnapshot.serializer()))
        assertEquals(snapshot("b"), store.get("key:b", PersistedFavoritesSnapshot.serializer()))
    }

    @Test
    fun put_sameKeyTwice_overwritesInsteadOfDuplicating() = runTest {
        val store = createStore()
        store.put("key:a", snapshot("old"), PersistedFavoritesSnapshot.serializer())
        store.put("key:a", snapshot("new"), PersistedFavoritesSnapshot.serializer())

        assertEquals(1, store.stats().entryCount)
        assertEquals(
            "new",
            store.get("key:a", PersistedFavoritesSnapshot.serializer())!!.items.single().id,
        )
    }
}
