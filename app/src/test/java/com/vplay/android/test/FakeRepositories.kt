/*
 * ViewModel 单元测试用仓储替身。
 *
 * 这些替身只实现测试显式覆盖的业务分支；未覆盖的 Emby 操作直接抛错，
 * 避免测试在无意间依赖未声明的调用路径。
 */

package com.vplay.android.test

import com.vplay.android.core.serialization.AppJson
import com.vplay.android.data.cache.CacheStats
import com.vplay.android.data.cache.ContentCacheStore
import com.vplay.android.data.settings.DanmakuChange
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.HomeSourceSelections
import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.data.settings.PlaybackPreferences
import com.vplay.android.data.settings.SettingsSnapshot
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.data.settings.clampDanmakuPreferences
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.DeviceProfile
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.PersonDetail
import com.vplay.android.domain.model.PersonWorkType
import com.vplay.android.domain.model.PlaybackInfo
import com.vplay.android.domain.model.PlaybackReport
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.domain.model.View
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.KSerializer

open class FakeEmbyRepository : EmbyRepository {
    override suspend fun getSeekThumbnails(
        session: EmbySession, itemId: String, mediaSourceId: String?,
    ): com.vplay.android.domain.model.SeekThumbnails? = unsupported("getSeekThumbnails")

    protected fun unsupported(methodName: String): Nothing {
        throw UnsupportedOperationException("Unexpected EmbyRepository call: $methodName")
    }

    override suspend fun authenticateByName(
        serverUrl: String,
        username: String,
        password: String?
    ): EmbySession = unsupported("authenticateByName")

    override suspend fun getUserViews(session: EmbySession): List<View> = unsupported("getUserViews")

    override suspend fun getLatestItems(
        session: EmbySession,
        query: Map<String, Any?>
    ): List<BaseItem> = unsupported("getLatestItems")

    override suspend fun getResumeItems(
        session: EmbySession,
        query: Map<String, Any?>
    ): List<BaseItem> = unsupported("getResumeItems")

    override suspend fun getUserItems(
        session: EmbySession,
        query: Map<String, Any?>
    ): ItemsPage<BaseItem> = unsupported("getUserItems")

    override suspend fun getUserItem(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?>
    ): BaseItem? = unsupported("getUserItem")

    override suspend fun getItemPeople(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?>
    ): List<Person> = unsupported("getItemPeople")

    override suspend fun getSimilarItems(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?>
    ): List<BaseItem> = unsupported("getSimilarItems")

    override suspend fun getShowSeasons(
        session: EmbySession,
        seriesId: String,
        query: Map<String, Any?>
    ): List<BaseItem> = unsupported("getShowSeasons")

    override suspend fun getShowEpisodes(
        session: EmbySession,
        seriesId: String,
        query: Map<String, Any?>
    ): ItemsPage<BaseItem> = unsupported("getShowEpisodes")

    override suspend fun getNextUp(
        session: EmbySession,
        query: Map<String, Any?>
    ): ItemsPage<BaseItem> = unsupported("getNextUp")

    override suspend fun getItemUserData(
        session: EmbySession,
        itemId: String
    ): UserItemData = unsupported("getItemUserData")

    override suspend fun getItemChapters(
        session: EmbySession,
        itemId: String
    ): List<Chapter> = unsupported("getItemChapters")

    override suspend fun setItemPlayedState(
        session: EmbySession,
        itemId: String,
        played: Boolean
    ): UserItemData = unsupported("setItemPlayedState")

    override suspend fun setItemFavoriteState(
        session: EmbySession,
        itemId: String,
        favorite: Boolean
    ): UserItemData = unsupported("setItemFavoriteState")

    override suspend fun getPlaybackInfo(
        session: EmbySession,
        itemId: String,
        userId: String,
        mediaSourceId: String?,
        audioStreamIndex: Int?,
        subtitleStreamIndex: Int?,
        maxStreamingBitrate: Long?,
        deviceProfile: DeviceProfile?,
        enableDirectPlay: Boolean,
        enableDirectStream: Boolean,
        enableTranscoding: Boolean
    ): PlaybackInfo = unsupported("getPlaybackInfo")

    override suspend fun reportPlaybackStarted(
        session: EmbySession,
        report: PlaybackReport
    ) {
        unsupported("reportPlaybackStarted")
    }

    override suspend fun reportPlaybackProgress(
        session: EmbySession,
        report: PlaybackReport
    ) {
        unsupported("reportPlaybackProgress")
    }

    override suspend fun reportPlaybackStopped(
        session: EmbySession,
        report: PlaybackReport
    ) {
        unsupported("reportPlaybackStopped")
    }

    override suspend fun startPlayback(
        session: EmbySession,
        itemId: String,
        mediaSourceId: String?,
        audioIndex: Int?,
        subtitleIndex: Int?
    ): PlaybackSession = unsupported("startPlayback")

    override suspend fun getPersonDetail(
        session: EmbySession,
        personId: String
    ): PersonDetail = unsupported("getPersonDetail")

    override suspend fun getPersonWorks(
        session: EmbySession,
        personId: String,
        workType: PersonWorkType,
        startIndex: Int,
        limit: Int
    ): ItemsPage<BaseItem> = unsupported("getPersonWorks")
}

class FakeSessionRepository(
    var savedSession: EmbySession? = null,
    var loadException: Exception? = null,
    var clearException: Exception? = null,
    initialAccounts: List<EmbySession> = emptyList(),
) : SessionRepository {

    var savedSessionValue: EmbySession? = null
    val savedAccounts: MutableList<EmbySession> = initialAccounts.toMutableList()

    init {
        savedSession?.let { session ->
            if (savedAccounts.none { accountKey(it) == accountKey(session) }) {
                savedAccounts.add(session)
            }
        }
    }

    override suspend fun saveSession(session: EmbySession) {
        savedSessionValue = session
        savedSession = session
        saveAccount(session)
    }

    override suspend fun saveAccount(account: EmbySession) {
        val key = accountKey(account)
        savedAccounts.removeAll { accountKey(it) == key }
        savedAccounts.add(0, account)
    }

    override suspend fun replaceAccount(
        previous: EmbySession,
        replacement: EmbySession,
        updateActiveSession: Boolean,
    ) {
        val previousKey = accountKey(previous)
        savedAccounts.removeAll { accountKey(it) == previousKey }
        saveAccount(replacement)
        if (updateActiveSession) {
            savedSessionValue = replacement
            savedSession = replacement
        }
    }

    override suspend fun loadSession(): EmbySession? {
        loadException?.let { throw it }
        return savedSession
    }

    override suspend fun clearSession(expectedToken: String?): Boolean {
        clearException?.let { throw it }
        if (expectedToken != null && savedSession?.accessToken != expectedToken) return false
        savedSession = null
        return true
    }

    override suspend fun loadAccounts(): List<EmbySession> {
        return if (savedAccounts.isNotEmpty()) {
            savedAccounts.toList()
        } else {
            savedSession?.let(::listOf).orEmpty()
        }
    }

    override suspend fun removeAccount(account: EmbySession, clearActiveSession: Boolean) {
        val key = accountKey(account)
        savedAccounts.removeAll { accountKey(it) == key }
        if (clearActiveSession) {
            savedSession = null
        }
    }

    override suspend fun getDeviceId(): String = "test-device-id"

    private fun accountKey(account: EmbySession): String =
        "${account.serverUrl.trimEnd('/')}::${account.userId}"
}

/**
 * 内存版内容缓存替身：走真实 JSON 编解码路径（与 FileContentCacheStore 相同序列化配置），
 * 保证测试覆盖 Persisted 快照的真实往返，而不是对象引用直通。
 */
class FakeContentCacheStore : ContentCacheStore {
    private val storage = mutableMapOf<String, String>()
    var clearException: Exception? = null
    var putCount = 0
        private set

    override suspend fun <T> get(key: String, serializer: KSerializer<T>): T? {
        val raw = storage[key] ?: return null
        return AppJson.json.decodeFromString(serializer, raw)
    }

    override suspend fun <T> put(key: String, value: T, serializer: KSerializer<T>) {
        putCount++
        storage[key] = AppJson.json.encodeToString(serializer, value)
    }

    override suspend fun remove(key: String) {
        storage.remove(key)
    }

    override suspend fun clear() {
        clearException?.let { throw it }
        storage.clear()
    }

    override suspend fun stats(): CacheStats = CacheStats(
        sizeBytes = storage.values.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() },
        entryCount = storage.size,
    )

    fun keys(): Set<String> = storage.keys.toSet()
}

/**
 * 首页三处来源筛选的设置替身：用例只改写关心的那处，未覆盖的方法沿用 [NoOpSettingsStore] 默认值
 * （即空列表 = 全部库）。写入按 kind 落内存，供断言"只改了自己的筛选"。
 */
class FakeHomeSourceSettingsStore(
    var featured: List<String> = emptyList(),
    var continueWatching: List<String> = emptyList(),
    var latestMedia: List<String> = emptyList(),
    danmaku: DanmakuPreferences = DanmakuPreferences(),
) : SettingsStore by NoOpSettingsStore {
    override suspend fun homeSources() = HomeSourceSelections(featured, continueWatching, latestMedia)
    override suspend fun playbackPreferences() = PlaybackPreferences(danmakuPreferences = danmaku)
    override suspend fun settingsSnapshot() = SettingsSnapshot(sources = homeSources(), playback = playbackPreferences())

    override suspend fun setFeaturedSourceViewIds(viewIds: List<String>) {
        featured = viewIds
    }

    override suspend fun setContinueWatchingViewIds(viewIds: List<String>) {
        continueWatching = viewIds
    }

    override suspend fun setLatestMediaViewIds(viewIds: List<String>) {
        latestMedia = viewIds
    }

    override val danmakuPreferencesFlow = MutableStateFlow(danmaku)
    val danmaku get() = danmakuPreferencesFlow.value

    override suspend fun updateDanmakuPreferences(change: DanmakuChange) {
        danmakuPreferencesFlow.value = clampDanmakuPreferences(change(danmaku))
    }
}
