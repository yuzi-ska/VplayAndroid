package com.vplay.android.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.authoredMessageOrFallback
import com.vplay.android.core.network.errorDetail
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.cache.ContentCacheStore
import com.vplay.android.data.cache.ImageCacheManager
import com.vplay.android.data.settings.DEFAULT_CONTINUE_WATCHING_VIEW_IDS
import com.vplay.android.data.settings.DEFAULT_DATA_CACHE_LIMIT_BYTES
import com.vplay.android.data.settings.DEFAULT_FEATURED_SOURCE_VIEW_IDS
import com.vplay.android.data.settings.DEFAULT_IMAGE_CACHE_LIMIT_BYTES
import com.vplay.android.data.settings.DEFAULT_LATEST_MEDIA_VIEW_IDS
import com.vplay.android.data.settings.DEFAULT_MONET_COLOR_ENABLED
import com.vplay.android.data.settings.DEFAULT_PREFERRED_SUBTITLE_LANGUAGE
import com.vplay.android.data.settings.DanmakuChange
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.DanmakuService
import com.vplay.android.data.settings.PreferredSubtitleLanguage
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.domain.model.View
import com.vplay.android.domain.query.filterDisplayableLibraries
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.ui.components.DanmakuPreferenceEditor
import kotlin.reflect.KProperty1
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 首页三个媒体库来源筛选，共用同一套 toggle/落盘语义，见 [SettingsViewModel.toggleHomeSourceView] */
enum class HomeSourceKind {
    FeaturedCarousel,
    ContinueWatching,
    LatestMedia,
}

/** 三处筛选的唯一读取映射：Screen 回显与 ViewModel 内部共用，避免两份 when 漂移 */
private val HomeSourceKind.field: KProperty1<SettingsUiState, List<String>>
    get() = when (this) {
        HomeSourceKind.FeaturedCarousel -> SettingsUiState::featuredSourceViewIds
        HomeSourceKind.ContinueWatching -> SettingsUiState::continueWatchingViewIds
        HomeSourceKind.LatestMedia -> SettingsUiState::latestMediaViewIds
    }

internal fun SettingsUiState.sourceViewIds(kind: HomeSourceKind): List<String> = kind.field.get(this)

private fun SettingsUiState.withSourceViewIds(kind: HomeSourceKind, viewIds: List<String>): SettingsUiState =
    when (kind) {
        HomeSourceKind.FeaturedCarousel -> copy(featuredSourceViewIds = viewIds)
        HomeSourceKind.ContinueWatching -> copy(continueWatchingViewIds = viewIds)
        HomeSourceKind.LatestMedia -> copy(latestMediaViewIds = viewIds)
    }

data class SettingsUiState(
    val imageCacheBytes: Long = 0L,
    val dataCacheBytes: Long = 0L,
    val imageCacheLimitBytes: Long = DEFAULT_IMAGE_CACHE_LIMIT_BYTES,
    val dataCacheLimitBytes: Long = DEFAULT_DATA_CACHE_LIMIT_BYTES,
    val preferredSubtitleLanguage: String = DEFAULT_PREFERRED_SUBTITLE_LANGUAGE,
    val monetColorEnabled: Boolean = DEFAULT_MONET_COLOR_ENABLED,
    // 首页来源筛选：空=全部库；可多选 viewId
    val featuredSourceViewIds: List<String> = DEFAULT_FEATURED_SOURCE_VIEW_IDS,
    val continueWatchingViewIds: List<String> = DEFAULT_CONTINUE_WATCHING_VIEW_IDS,
    val latestMediaViewIds: List<String> = DEFAULT_LATEST_MEDIA_VIEW_IDS,
    val libraryViews: List<View> = emptyList(),
    val danmakuService: DanmakuService = DanmakuService(),
    val savingDanmakuService: Boolean = false,
    val danmakuPreferences: DanmakuPreferences = DanmakuPreferences(),
    val isClearingCache: Boolean = false,
    // 操作失败的一次性提示文案（清除失败/保存失败）
    val message: String? = null,
    // 「查看详细」用的原始报错，只进详情弹窗，不拼进 message
    val messageDetail: String? = null,
)

class SettingsViewModel(
    private val settingsStore: SettingsStore,
    private val contentCache: ContentCacheStore,
    private val imageCacheManager: ImageCacheManager,
    private val embyRepository: EmbyRepository? = null,
    private val sessionRepository: SessionRepository? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()
    private val danmakuEditor = DanmakuPreferenceEditor(
        viewModelScope, settingsStore,
        onChanged = { value -> _uiState.update { it.copy(danmakuPreferences = value) } },
        onSaveFailure = { e ->
            _uiState.update { it.copy(message = "弹幕设置保存失败，请重试", messageDetail = errorDetail(e)) }
        },
    )
    private var refreshJob: Job? = null
    // 本地快照读取期间只保护实际编辑过的字段，包括改回原值的操作。
    private var editedDuringRead: MutableSet<KProperty1<SettingsUiState, *>>? = null
    // 同一项可能连续写入多次，每笔完成时只移除一次。
    private val pendingWrites = mutableListOf<KProperty1<SettingsUiState, *>>()
    private var monetColorRequestGeneration = 0L

    init {
        refresh()
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            // 本地数据（缓存统计/DataStore）毫秒级返回，先行落屏；
            // 媒体库列表要走网络，放后面单独更新，不许把本地展示阻塞在网络超时上
            runCatchingCancellable {
                val edited = pendingWrites.toMutableSet()
                editedDuringRead = edited
                val imageBytes = imageCacheManager.sizeBytes()
                val dataStats = contentCache.stats()
                val settings = settingsStore.settingsSnapshot()
                danmakuEditor.initialize(settings.playback.danmakuPreferences)
                _uiState.update { state ->
                    fun <T> merge(field: KProperty1<SettingsUiState, T>, stored: T): T =
                        if (field in edited) field.get(state) else stored

                    state.copy(
                        imageCacheBytes = merge(SettingsUiState::imageCacheBytes, imageBytes),
                        dataCacheBytes = merge(SettingsUiState::dataCacheBytes, dataStats.sizeBytes),
                        imageCacheLimitBytes = merge(SettingsUiState::imageCacheLimitBytes, settings.imageCacheLimitBytes),
                        dataCacheLimitBytes = merge(SettingsUiState::dataCacheLimitBytes, settings.dataCacheLimitBytes),
                        preferredSubtitleLanguage = merge(SettingsUiState::preferredSubtitleLanguage, settings.playback.preferredSubtitleLanguage),
                        monetColorEnabled = merge(SettingsUiState::monetColorEnabled, settings.monetColorEnabled),
                        featuredSourceViewIds = merge(SettingsUiState::featuredSourceViewIds, settings.sources.featuredViewIds),
                        continueWatchingViewIds = merge(SettingsUiState::continueWatchingViewIds, settings.sources.continueWatchingViewIds),
                        latestMediaViewIds = merge(SettingsUiState::latestMediaViewIds, settings.sources.latestMediaViewIds),
                        danmakuService = merge(SettingsUiState::danmakuService, settings.danmakuService ?: state.danmakuService),
                    )
                }
            }.onFailure { e ->
                Logger.w(TAG, "Refresh local settings failed", e)
            }
            editedDuringRead = null
            // null=网络失败：保留上一次成功加载的列表，瞬时抖动不清空精选来源 sheet
            loadLibraryViews()?.let { views ->
                _uiState.update { it.copy(libraryViews = views) }
            }
        }
    }

    fun clearCache() {
        if (_uiState.value.isClearingCache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            runCatchingCancellable {
                contentCache.clear()
                imageCacheManager.clear()
                val imageBytes = imageCacheManager.sizeBytes()
                val dataStats = contentCache.stats()
                editedDuringRead?.add(SettingsUiState::imageCacheBytes)
                editedDuringRead?.add(SettingsUiState::dataCacheBytes)
                _uiState.update { state ->
                    state.copy(
                        isClearingCache = false,
                        imageCacheBytes = imageBytes,
                        dataCacheBytes = dataStats.sizeBytes,
                    )
                }
            }.onFailure { e ->
                _uiState.update { state ->
                    state.copy(
                        isClearingCache = false,
                        message = authoredMessageOrFallback(e.message, "清除缓存失败，请重试"),
                        messageDetail = errorDetail(e),
                    )
                }
            }
        }
    }

    fun setImageCacheLimit(bytes: Long) {
        saveSetting(SettingsUiState::imageCacheLimitBytes) {
            settingsStore.setImageCacheLimitBytes(bytes)
            _uiState.update { it.copy(imageCacheLimitBytes = bytes) }
        }
    }

    fun setDataCacheLimit(bytes: Long) {
        saveSetting(SettingsUiState::dataCacheLimitBytes) {
            settingsStore.setDataCacheLimitBytes(bytes)
            _uiState.update { it.copy(dataCacheLimitBytes = bytes) }
        }
    }

    fun setMonetColorEnabled(enabled: Boolean) {
        val previous = _uiState.value.monetColorEnabled
        val generation = ++monetColorRequestGeneration
        _uiState.update { it.copy(monetColorEnabled = enabled) }
        saveSetting(SettingsUiState::monetColorEnabled, onFailure = { state ->
            if (generation == monetColorRequestGeneration) state.copy(monetColorEnabled = previous) else null
        }) {
            settingsStore.setMonetColorEnabled(enabled)
        }
    }

    fun setPreferredSubtitleLanguage(code: String) {
        val normalized = PreferredSubtitleLanguage.fromCode(code).code
        saveSetting(SettingsUiState::preferredSubtitleLanguage) {
            settingsStore.setPreferredSubtitleLanguage(normalized)
            _uiState.update { it.copy(preferredSubtitleLanguage = normalized) }
        }
    }

    private fun saveSetting(
        field: KProperty1<SettingsUiState, *>,
        onFailure: (SettingsUiState) -> SettingsUiState? = { it },
        write: suspend () -> Unit,
    ) {
        editedDuringRead?.add(field)
        pendingWrites.add(field)
        viewModelScope.launch {
            try {
                write()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { state ->
                    onFailure(state)?.copy(
                        message = authoredMessageOrFallback(e.message, "保存设置失败，请重试"),
                        messageDetail = errorDetail(e),
                    ) ?: state
                }
            } finally {
                pendingWrites.remove(field)
            }
        }
    }

    /**
     * 切换某个媒体库是否参与首页来源 [kind]。
     * - 空列表（全部模式）下点某库 = 排除该库，设为所有其他库 ID
     * - 非空列表下点某库 = toggle add/remove
     * - toggle 后若所有库都在列表中，简化为空列表（等价全部库）
     * 这样 UI 上空列表 = 所有库都勾选（视觉直观），取消某库 = 排除该库
     */
    fun toggleHomeSourceView(kind: HomeSourceKind, viewId: String) {
        val id = viewId.trim()
        if (id.isEmpty()) return
        // 计算与状态更新全程无挂起点：快速连点时后一次点击读到的一定是前一次的结果，
        // 不会在 DataStore 写盘期间读到过期选择互相覆盖
        val current = _uiState.value.sourceViewIds(kind)
        val allViewIds = _uiState.value.libraryViews.map { it.id }
        val next: List<String> = when {
            current.isEmpty() -> {
                // 全部模式：排除点击的库，设为所有其他库
                if (allViewIds.isEmpty() || allViewIds.size == 1 && allViewIds.first() == id) {
                    // 极端兜底：只有一个库且要排除它，保持全部模式（避免来源为空）
                    emptyList()
                } else {
                    allViewIds.filter { it != id }
                }
            }
            id in current -> {
                // 至少保留一个库：取消最后一个已选库会落盘为空列表=全部库，把
                // 用户"一个都不要"静默反转成"全都要"，直接忽略该点击（同搜索类型筛选的先例）
                if (current.size == 1) return
                current - id
            }
            else -> {
                val added = (current + id).distinct()
                // toggle 后如果所有库都在列表中，简化为空列表（等价全部库）
                if (allViewIds.isNotEmpty() && added.toSet() == allViewIds.toSet()) emptyList() else added
            }
        }
        persistHomeSourceIds(kind, next)
    }

    /** 恢复默认：该来源从全部媒体库取内容 */
    fun clearHomeSourceViews(kind: HomeSourceKind) {
        persistHomeSourceIds(kind, emptyList())
    }

    fun saveDanmakuService(input: DanmakuService) {
        if (_uiState.value.savingDanmakuService) return
        val service = input.normalized() ?: return
        _uiState.update { it.copy(savingDanmakuService = true) }
        viewModelScope.launch {
            val saved = runCatchingCancellable { settingsStore.setDanmakuService(service) }.isSuccess
            if (saved) editedDuringRead?.add(SettingsUiState::danmakuService)
            _uiState.update { state ->
                state.copy(
                    savingDanmakuService = false,
                    danmakuService = if (saved) service else state.danmakuService,
                    message = when {
                        !saved -> "保存弹幕服务失败，请重试"
                        service.baseUrl.isEmpty() -> "已清空弹幕服务"
                        else -> "已保存，下次播放生效"
                    },
                    messageDetail = null,
                )
            }
        }
    }

    fun setDanmakuEnabled(enabled: Boolean) = danmakuEditor.setEnabled(enabled)

    fun previewDanmakuPreferences(change: DanmakuChange) = danmakuEditor.preview(change)

    fun commitDanmakuPreferences() = danmakuEditor.commit()

    fun addDanmakuBlockedKeyword(keyword: String) = danmakuEditor.addBlockedKeyword(keyword)

    fun removeDanmakuBlockedKeyword(keyword: String) = danmakuEditor.removeBlockedKeyword(keyword)

    private fun persistHomeSourceIds(kind: HomeSourceKind, next: List<String>) {
        _uiState.update { it.withSourceViewIds(kind, next) }
        saveSetting(kind.field) { writeSourceViewIds(kind, next) }
    }

    private suspend fun writeSourceViewIds(kind: HomeSourceKind, viewIds: List<String>) {
        when (kind) {
            HomeSourceKind.FeaturedCarousel -> settingsStore.setFeaturedSourceViewIds(viewIds)
            HomeSourceKind.ContinueWatching -> settingsStore.setContinueWatchingViewIds(viewIds)
            HomeSourceKind.LatestMedia -> settingsStore.setLatestMediaViewIds(viewIds)
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null, messageDetail = null) }
    }

    /** 返回 null 表示网络失败（调用方保留旧值）；未登录/未注入依赖返回空列表（真没有库可选） */
    private suspend fun loadLibraryViews(): List<View>? {
        val emby = embyRepository ?: return emptyList()
        val sessions = sessionRepository ?: return emptyList()
        return try {
            val session = sessions.loadSession() ?: return emptyList()
            emby.getUserViews(session).filterDisplayableLibraries()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Load library views for featured settings failed", e)
            null
        }
    }

    private companion object {
        private const val TAG = "SettingsViewModel"
    }
}

/** 缓存占用/档位的展示文本：整 GB 显示 GB，其余 MB，小于 1MB 显示 <1 MB */
internal fun formatCacheSize(bytes: Long): String {
    val megabyte = 1024L * 1024L
    val gigabyte = 1024L * megabyte
    return when {
        bytes <= 0L -> "0 MB"
        bytes >= gigabyte && bytes % gigabyte == 0L -> "${bytes / gigabyte} GB"
        bytes >= megabyte -> "${bytes / megabyte} MB"
        else -> "<1 MB"
    }
}
