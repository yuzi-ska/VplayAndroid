package com.vplay.android.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplay.android.core.log.Logger
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.data.session.AndroidKeystoreTokenProtector
import com.vplay.android.data.session.SessionTokenProtector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vplay.android.core.util.UrlUtil
import com.vplay.android.core.util.runCatchingCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.io.IOException

internal val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "vplay_settings")

private const val TAG = "SettingsStore"

const val MEGABYTE = 1024L * 1024L

// 默认值保持现状：图片 100MB 与 AppContainer 原硬编码一致，数据快照百 KB 级 10MB 足够
val DEFAULT_IMAGE_CACHE_LIMIT_BYTES = 100L * MEGABYTE
val DEFAULT_DATA_CACHE_LIMIT_BYTES = 10L * MEGABYTE

// 设置页滑块区间（字节）：图片 100MB-2000MB 步进 100MB，数据 10MB-100MB 步进 10MB
val IMAGE_CACHE_LIMIT_MIN_BYTES = 100L * MEGABYTE
val IMAGE_CACHE_LIMIT_MAX_BYTES = 2000L * MEGABYTE
val IMAGE_CACHE_LIMIT_STEP_BYTES = 100L * MEGABYTE
val DATA_CACHE_LIMIT_MIN_BYTES = 10L * MEGABYTE
val DATA_CACHE_LIMIT_MAX_BYTES = 100L * MEGABYTE
val DATA_CACHE_LIMIT_STEP_BYTES = 10L * MEGABYTE

/** 空串=不指定；语言码用 ISO 风格，匹配时会做别名兼容（zh/chi/zho 等） */
const val DEFAULT_PREFERRED_SUBTITLE_LANGUAGE = ""

/**
 * 播放画面比例模式（播放设置面板）：对齐主流流媒体播放器的比例选项。
 * - FIT：自适应，保持片源比例完整显示（默认，与既有行为一致）
 * - STRETCH：拉伸铺满，非等比铺满屏幕
 * - CROP：裁剪铺满，等比放大到铺满、裁掉溢出边缘
 * - RATIO_16_9 / RATIO_4_3：把画面限制在固定比例窗口内
 */
enum class DisplayAspectMode {
    FIT,
    STRETCH,
    CROP,
    RATIO_16_9,
    RATIO_4_3,
}

/** 默认自适应：不能因为新增设置项静默改变用户既有观感 */
val DEFAULT_DISPLAY_ASPECT_MODE = DisplayAspectMode.FIT

/**
 * 存储值解析：未知/损坏值一律回退默认自适应。
 * 枚举名直存即可，改名视为新值，不做历史兼容。
 */
internal fun resolveDisplayAspectMode(stored: String?): DisplayAspectMode =
    stored?.let { raw -> DisplayAspectMode.entries.firstOrNull { it.name == raw } }
        ?: DEFAULT_DISPLAY_ASPECT_MODE

/**
 * 片尾自动连播偏好。默认开启：接入设置前播放器就是无条件连播，
 * 默认值必须保持既有行为，不能靠新增设置项静默改变用户已有体验。
 */
const val DEFAULT_AUTO_PLAY_NEXT_ENABLED = true

/**
 * 全局莫奈取色偏好。默认开启：Android 12+ 跟随系统壁纸动态配色，详情页同步启用海报取色；
 * 关闭或系统/海报取色失效时统一回退应用默认主题色（VplayBlue）。
 */
const val DEFAULT_MONET_COLOR_ENABLED = true

/**
 * 精选轮播来源媒体库 id 列表。
 * 空列表=全部媒体库；非空=仅从所选库抽取（可多选）。
 */
val DEFAULT_FEATURED_SOURCE_VIEW_IDS: List<String> = emptyList()

/** 继续观看来源媒体库 id 列表。空列表=全部媒体库；非空=仅展示所选库的续看条目（可多选）。 */
val DEFAULT_CONTINUE_WATCHING_VIEW_IDS: List<String> = emptyList()

/** 最新媒体（首页每库最近添加一排）来源媒体库 id 列表。空列表=全部媒体库；非空=仅参与所选库（可多选）。 */
val DEFAULT_LATEST_MEDIA_VIEW_IDS: List<String> = emptyList()

/**
 * 弹幕偏好：全部用百分比整数，滑块步进与序列化都稳定（避免浮点噪声）。
 * 值域在编解码处统一夹取，UI 与渲染层拿不到非法值。
 */
@Serializable
data class DanmakuPreferences(
    val enabled: Boolean = DEFAULT_DANMAKU_ENABLED,
    val fontScalePercent: Int = DEFAULT_DANMAKU_FONT_SCALE_PERCENT,
    val densityPercent: Int = DEFAULT_DANMAKU_DENSITY_PERCENT,
    val opacityPercent: Int = DEFAULT_DANMAKU_OPACITY_PERCENT,
    val speedPercent: Int = DEFAULT_DANMAKU_SPEED_PERCENT,
    val displayAreaPercent: Int = DEFAULT_DANMAKU_DISPLAY_AREA_PERCENT,
    val blockedKeywords: List<String> = emptyList(),
)

/** 只修改本次操作涉及的字段，预览和事务写入使用同一变换。 */
typealias DanmakuChange = (DanmakuPreferences) -> DanmakuPreferences

/** 默认开：弹幕源未配置时功能整体降级为"未配置"，不会因为默认值而产生意外请求 */
const val DEFAULT_DANMAKU_ENABLED = true

const val DANMAKU_FONT_SCALE_MIN_PERCENT = 60
const val DANMAKU_FONT_SCALE_MAX_PERCENT = 160
const val DANMAKU_FONT_SCALE_STEP_PERCENT = 10
const val DEFAULT_DANMAKU_FONT_SCALE_PERCENT = 100

/** 密度 = 同屏弹幕上限，100% 对应 [DANMAKU_MAX_ON_SCREEN_AT_FULL_DENSITY] 条 */
const val DANMAKU_DENSITY_MIN_PERCENT = 30
const val DANMAKU_DENSITY_MAX_PERCENT = 100
const val DANMAKU_DENSITY_STEP_PERCENT = 10
const val DEFAULT_DANMAKU_DENSITY_PERCENT = 100
const val DANMAKU_MAX_ON_SCREEN_AT_FULL_DENSITY = 80

const val DANMAKU_OPACITY_MIN_PERCENT = 10
const val DANMAKU_OPACITY_MAX_PERCENT = 100
const val DANMAKU_OPACITY_STEP_PERCENT = 10
const val DEFAULT_DANMAKU_OPACITY_PERCENT = 100

/** 100% = 默认 8 秒横穿屏幕 */
const val DANMAKU_SPEED_MIN_PERCENT = 50
const val DANMAKU_SPEED_MAX_PERCENT = 200
const val DANMAKU_SPEED_STEP_PERCENT = 10
const val DEFAULT_DANMAKU_SPEED_PERCENT = 100

/** 弹幕显示区域：默认只占上方 80%，底部留给字幕 */
const val DANMAKU_DISPLAY_AREA_MIN_PERCENT = 10
const val DANMAKU_DISPLAY_AREA_MAX_PERCENT = 100
const val DANMAKU_DISPLAY_AREA_STEP_PERCENT = 5
const val DEFAULT_DANMAKU_DISPLAY_AREA_PERCENT = 80

/** 屏蔽词条数上限：超出忽略，避免偏好文件被拖大 */
const val DANMAKU_BLOCKED_KEYWORDS_MAX = 50

/** 单条屏蔽词长度上限，限制逐条弹幕做子串匹配的开销。 */
const val DANMAKU_BLOCKED_KEYWORD_MAX_LENGTH = 32

/** 密度百分比 → 同屏上限；渲染引擎与 UI 提示共用同一换算 */
fun danmakuMaxOnScreen(densityPercent: Int): Int =
    (DANMAKU_MAX_ON_SCREEN_AT_FULL_DENSITY * densityPercent / 100).coerceAtLeast(1)

/**
 * 滑块百分比吸附：按步进取整后夹进区间。播放器面板与设置页两个滑块共用，
 * 避免"两处同样的取整逻辑各自漂移"。
 */
fun snapDanmakuPercent(raw: Float, minPercent: Int, maxPercent: Int, stepPercent: Int): Int {
    val clamped = raw.coerceIn(minPercent.toFloat(), maxPercent.toFloat())
    if (stepPercent <= 0) return clamped.toInt()
    val snapped = (kotlin.math.round(clamped / stepPercent) * stepPercent).toInt()
    return snapped.coerceIn(minPercent, maxPercent)
}

/** Material3 Slider 的 steps = 区间内中间刻度数；区间不足一格时退化为 0（不画刻度） */
fun danmakuSliderSteps(minPercent: Int, maxPercent: Int, stepPercent: Int): Int =
    if (stepPercent <= 0) 0 else ((maxPercent - minPercent) / stepPercent - 1).coerceAtLeast(0)

/**
 * 媒体库排序持久化的容量上限：64 账号 × 每账号 64 个库。
 * 实际占用（1 账号 × 10 库）约 1KB，达上限的极端 blob 也仅几十 KB，超出即丢弃最旧条目。
 */
internal const val LIBRARY_SORT_MAX_ACCOUNTS = 64
internal const val LIBRARY_SORT_MAX_VIEWS_PER_ACCOUNT = 64

@Serializable
private data class LibrarySortEntry(val viewId: String, val modeName: String)

@Serializable
data class DanmakuService(
    val baseUrl: String = "",
    val token: String = "",
    @Transient val legacy: Boolean = false,
) {
    val host: String get() = baseUrl.substringAfter("://").substringBefore('/')

    fun withAddress(input: String): DanmakuService =
        if (input == baseUrl) this else DanmakuService(input)

    fun normalized(): DanmakuService? {
        val url = UrlUtil.danmakuBaseUrl(baseUrl) ?: return null
        val credential = token.trim()
        if (url.isEmpty() && credential.isNotEmpty()) return null
        if (credential == "." || credential == ".." ||
            credential.any { it.isWhitespace() || it.isISOControl() || it in "/\\?#" }
        ) return null
        return DanmakuService(url, credential)
    }

    override fun toString() = "DanmakuService(configured=${baseUrl.isNotEmpty()})"
}

data class HomeSourceSelections(
    val featuredViewIds: List<String> = DEFAULT_FEATURED_SOURCE_VIEW_IDS,
    val continueWatchingViewIds: List<String> = DEFAULT_CONTINUE_WATCHING_VIEW_IDS,
    val latestMediaViewIds: List<String> = DEFAULT_LATEST_MEDIA_VIEW_IDS,
)

data class PlaybackPreferences(
    val preferredSubtitleLanguage: String = DEFAULT_PREFERRED_SUBTITLE_LANGUAGE,
    val danmakuPreferences: DanmakuPreferences = DanmakuPreferences(),
    val autoPlayNextEnabled: Boolean = DEFAULT_AUTO_PLAY_NEXT_ENABLED,
    val displayAspectMode: DisplayAspectMode = DEFAULT_DISPLAY_ASPECT_MODE,
)

data class SettingsSnapshot(
    val imageCacheLimitBytes: Long = DEFAULT_IMAGE_CACHE_LIMIT_BYTES,
    val dataCacheLimitBytes: Long = DEFAULT_DATA_CACHE_LIMIT_BYTES,
    val monetColorEnabled: Boolean = DEFAULT_MONET_COLOR_ENABLED,
    val sources: HomeSourceSelections = HomeSourceSelections(),
    val playback: PlaybackPreferences = PlaybackPreferences(),
    // 解密失败时由页面保留已加载的服务。
    val danmakuService: DanmakuService? = DanmakuService(),
)

interface SettingsStore {
    suspend fun settingsSnapshot(): SettingsSnapshot
    suspend fun homeSources(): HomeSourceSelections
    suspend fun playbackPreferences(): PlaybackPreferences
    suspend fun imageCacheLimitBytes(): Long
    suspend fun setImageCacheLimitBytes(value: Long)
    suspend fun dataCacheLimitBytes(): Long
    suspend fun setDataCacheLimitBytes(value: Long)
    suspend fun preferredSubtitleLanguage(): String
    suspend fun setPreferredSubtitleLanguage(value: String)
    /**
     * 片尾是否自动连播下一集。播放器在每次片尾决策时重新读取，
     * 因此播放途中在设置页改动，下一集片尾即生效。
     */
    suspend fun autoPlayNextEnabled(): Boolean
    suspend fun setAutoPlayNextEnabled(value: Boolean)
    suspend fun setFeaturedSourceViewIds(viewIds: List<String>)
    suspend fun setContinueWatchingViewIds(viewIds: List<String>)
    suspend fun setLatestMediaViewIds(viewIds: List<String>)
    suspend fun danmakuService(): DanmakuService
    suspend fun setDanmakuService(value: DanmakuService)
    suspend fun reserveAutomaticUpdateCheck(nowMs: Long): Boolean
    val danmakuPreferencesFlow: Flow<DanmakuPreferences>
    suspend fun updateDanmakuPreferences(change: DanmakuChange)
    /** 播放器画面比例模式（全局偏好，跨内容记忆） */
    suspend fun setDisplayAspectMode(value: DisplayAspectMode)
    /** 全局莫奈取色开关变化流（供根主题 VplayTheme 实时响应，不因无关偏好写入重组） */
    val monetColorEnabledFlow: Flow<Boolean>
    /** 是否启用全局莫奈取色（系统动态配色 + 详情页海报取色）；关闭或取色失效时使用默认主题色 */
    suspend fun monetColorEnabled(): Boolean
    suspend fun setMonetColorEnabled(value: Boolean)
    /** 该账号该库持久化的排序模式名；null = 未存储（调用方回退 ALL） */
    suspend fun librarySortMode(accountKey: String, viewId: String): String?
    suspend fun setLibrarySortMode(accountKey: String, viewId: String, modeName: String)
}

/** 测试/默认空实现：所有读取返回默认值，写入丢弃 */
object NoOpSettingsStore : SettingsStore {
    override suspend fun settingsSnapshot() = SettingsSnapshot()
    override suspend fun homeSources() = HomeSourceSelections()
    override suspend fun playbackPreferences() = PlaybackPreferences()
    override suspend fun imageCacheLimitBytes(): Long = DEFAULT_IMAGE_CACHE_LIMIT_BYTES
    override suspend fun setImageCacheLimitBytes(value: Long) = Unit
    override suspend fun dataCacheLimitBytes(): Long = DEFAULT_DATA_CACHE_LIMIT_BYTES
    override suspend fun setDataCacheLimitBytes(value: Long) = Unit
    override suspend fun preferredSubtitleLanguage(): String = DEFAULT_PREFERRED_SUBTITLE_LANGUAGE
    override suspend fun setPreferredSubtitleLanguage(value: String) = Unit
    override suspend fun autoPlayNextEnabled(): Boolean = DEFAULT_AUTO_PLAY_NEXT_ENABLED
    override suspend fun setAutoPlayNextEnabled(value: Boolean) = Unit
    override suspend fun setFeaturedSourceViewIds(viewIds: List<String>) = Unit
    override suspend fun setContinueWatchingViewIds(viewIds: List<String>) = Unit
    override suspend fun setLatestMediaViewIds(viewIds: List<String>) = Unit
    override suspend fun danmakuService() = DanmakuService()
    override suspend fun setDanmakuService(value: DanmakuService) = Unit
    override suspend fun reserveAutomaticUpdateCheck(nowMs: Long): Boolean = false
    override val danmakuPreferencesFlow = flowOf(DanmakuPreferences())
    override suspend fun updateDanmakuPreferences(change: DanmakuChange) = Unit
    override suspend fun setDisplayAspectMode(value: DisplayAspectMode) = Unit
    override val monetColorEnabledFlow: Flow<Boolean> = flowOf(DEFAULT_MONET_COLOR_ENABLED)
    override suspend fun monetColorEnabled(): Boolean = DEFAULT_MONET_COLOR_ENABLED
    override suspend fun setMonetColorEnabled(value: Boolean) = Unit
    override suspend fun librarySortMode(accountKey: String, viewId: String): String? = null
    override suspend fun setLibrarySortMode(accountKey: String, viewId: String, modeName: String) = Unit
}

class DataStoreSettingsStore(
    private val context: Context,
    private val protector: SessionTokenProtector = AndroidKeystoreTokenProtector.default(),
) : SettingsStore {

    private object PreferencesKeys {
        val IMAGE_CACHE_LIMIT_BYTES = longPreferencesKey("image_cache_limit_bytes")
        val DATA_CACHE_LIMIT_BYTES = longPreferencesKey("data_cache_limit_bytes")
        val PREFERRED_SUBTITLE_LANGUAGE = stringPreferencesKey("preferred_subtitle_language")
        val AUTO_PLAY_NEXT_ENABLED = booleanPreferencesKey("auto_play_next_enabled")
        // 逗号分隔的 viewId 列表；空串=全部库。兼容旧键 featured_source_view_id（单选）
        val FEATURED_SOURCE_VIEW_IDS = stringPreferencesKey("featured_source_view_ids")
        val FEATURED_SOURCE_VIEW_ID_LEGACY = stringPreferencesKey("featured_source_view_id")
        // 首页另两个来源筛选（新键，无历史数据，不做单选迁移）
        val CONTINUE_WATCHING_VIEW_IDS = stringPreferencesKey("continue_watching_view_ids")
        val LATEST_MEDIA_VIEW_IDS = stringPreferencesKey("latest_media_view_ids")
        val LEGACY_DANMAKU_BASE_URL = stringPreferencesKey("danmaku_base_url")
        val DANMAKU_SERVICE = stringPreferencesKey("danmaku_service")
        val LAST_UPDATE_CHECK = longPreferencesKey("last_update_check_ms")
        val DANMAKU_PREFERENCES = stringPreferencesKey("danmaku_preferences")
        // 播放器画面比例模式：存枚举名，未知值读取时回退自适应
        val DISPLAY_ASPECT_MODE = stringPreferencesKey("display_aspect_mode")
        // 全局莫奈取色开关：缺省为 true
        val MONET_COLOR_ENABLED = booleanPreferencesKey("monet_color_enabled")
        // 媒体库排序持久化：单一固定键存 JSON blob（accountKey → viewId → 模式名）
        val LIBRARY_SORT_MODES = stringPreferencesKey("library_sort_modes")
    }

    override suspend fun imageCacheLimitBytes(): Long {
        return preferences().limit(PreferencesKeys.IMAGE_CACHE_LIMIT_BYTES, DEFAULT_IMAGE_CACHE_LIMIT_BYTES)
    }

    override suspend fun setImageCacheLimitBytes(value: Long) {
        writeLimit(PreferencesKeys.IMAGE_CACHE_LIMIT_BYTES, value)
    }

    override suspend fun dataCacheLimitBytes(): Long {
        return preferences().limit(PreferencesKeys.DATA_CACHE_LIMIT_BYTES, DEFAULT_DATA_CACHE_LIMIT_BYTES)
    }

    override suspend fun setDataCacheLimitBytes(value: Long) {
        writeLimit(PreferencesKeys.DATA_CACHE_LIMIT_BYTES, value)
    }

    override suspend fun preferredSubtitleLanguage() = preferences().subtitleLanguage()

    override suspend fun setPreferredSubtitleLanguage(value: String) {
        context.settingsDataStore.edit { preferences ->
            preferences[PreferencesKeys.PREFERRED_SUBTITLE_LANGUAGE] = value.trim()
        }
    }

    override suspend fun autoPlayNextEnabled() =
        resolveAutoPlayNextEnabled(preferences()[PreferencesKeys.AUTO_PLAY_NEXT_ENABLED])

    override suspend fun setAutoPlayNextEnabled(value: Boolean) {
        context.settingsDataStore.edit { preferences ->
            preferences[PreferencesKeys.AUTO_PLAY_NEXT_ENABLED] = value
        }
    }

    private suspend fun preferences(): Preferences = try {
        context.settingsDataStore.data.first()
    } catch (e: IOException) {
        emptyPreferences()
    }

    private fun Preferences.subtitleLanguage() = this[PreferencesKeys.PREFERRED_SUBTITLE_LANGUAGE]?.trim().orEmpty()

    private fun Preferences.sources() = HomeSourceSelections(
        featuredViewIds = resolveFeaturedSourceViewIds(
            multiRaw = this[PreferencesKeys.FEATURED_SOURCE_VIEW_IDS],
            legacyRaw = this[PreferencesKeys.FEATURED_SOURCE_VIEW_ID_LEGACY],
        ),
        continueWatchingViewIds = this[PreferencesKeys.CONTINUE_WATCHING_VIEW_IDS]?.let(::decodeSourceViewIds)
            ?: DEFAULT_CONTINUE_WATCHING_VIEW_IDS,
        latestMediaViewIds = this[PreferencesKeys.LATEST_MEDIA_VIEW_IDS]?.let(::decodeSourceViewIds)
            ?: DEFAULT_LATEST_MEDIA_VIEW_IDS,
    )

    private fun Preferences.playback() = PlaybackPreferences(
        preferredSubtitleLanguage = subtitleLanguage(),
        danmakuPreferences = decodeDanmakuPreferences(this[PreferencesKeys.DANMAKU_PREFERENCES]),
        autoPlayNextEnabled = resolveAutoPlayNextEnabled(this[PreferencesKeys.AUTO_PLAY_NEXT_ENABLED]),
        displayAspectMode = resolveDisplayAspectMode(this[PreferencesKeys.DISPLAY_ASPECT_MODE]),
    )

    override suspend fun homeSources() = preferences().sources()

    override suspend fun playbackPreferences() = preferences().playback()

    override suspend fun settingsSnapshot() = withContext(Dispatchers.IO) {
        val prefs = context.settingsDataStore.data.first()
        SettingsSnapshot(
            imageCacheLimitBytes = prefs.limit(PreferencesKeys.IMAGE_CACHE_LIMIT_BYTES, DEFAULT_IMAGE_CACHE_LIMIT_BYTES),
            dataCacheLimitBytes = prefs.limit(PreferencesKeys.DATA_CACHE_LIMIT_BYTES, DEFAULT_DATA_CACHE_LIMIT_BYTES),
            monetColorEnabled = resolveMonetColorEnabled(prefs[PreferencesKeys.MONET_COLOR_ENABLED]),
            sources = prefs.sources(),
            playback = prefs.playback(),
            danmakuService = runCatchingCancellable { decodeService(prefs) }.getOrNull(),
        )
    }

    override suspend fun setFeaturedSourceViewIds(viewIds: List<String>) {
        val encoded = encodeSourceViewIds(viewIds)
        context.settingsDataStore.edit { preferences ->
            preferences[PreferencesKeys.FEATURED_SOURCE_VIEW_IDS] = encoded
            // 清掉旧单选键，避免下次读到过期值
            preferences.remove(PreferencesKeys.FEATURED_SOURCE_VIEW_ID_LEGACY)
        }
    }

    override suspend fun setContinueWatchingViewIds(viewIds: List<String>) {
        writeViewIds(PreferencesKeys.CONTINUE_WATCHING_VIEW_IDS, viewIds)
    }

    override suspend fun setLatestMediaViewIds(viewIds: List<String>) {
        writeViewIds(PreferencesKeys.LATEST_MEDIA_VIEW_IDS, viewIds)
    }

    private suspend fun writeViewIds(key: Preferences.Key<String>, viewIds: List<String>) {
        val encoded = encodeSourceViewIds(viewIds)
        context.settingsDataStore.edit { preferences ->
            preferences[key] = encoded
        }
    }

    override suspend fun danmakuService(): DanmakuService = withContext(Dispatchers.IO) {
        decodeService(context.settingsDataStore.data.first())
    }

    private fun decodeService(prefs: Preferences): DanmakuService {
        val stored = prefs[PreferencesKeys.DANMAKU_SERVICE]
        if (stored != null) {
            val json = protector.unprotect(stored)
            return runCatching { AppJson.decodeFromString<DanmakuService>(json).normalized() }
                .getOrNull() ?: DanmakuService()
        }
        val url = prefs[PreferencesKeys.LEGACY_DANMAKU_BASE_URL]
            ?.let(protector::unprotect)?.let(UrlUtil::danmakuBaseUrl).orEmpty()
        // 旧路径可能是代理目录或令牌，沿用原请求，编辑时隐藏路径。
        return DanmakuService(url, legacy = '/' in url.substringAfter("://"))
    }

    override suspend fun setDanmakuService(value: DanmakuService) {
        val service = requireNotNull(value.normalized())
        val encrypted = if (service.baseUrl.isEmpty()) null else withContext(Dispatchers.IO) {
            // 地址与授权加密成一份快照，避免换域名时读到上一组令牌。
            val json = AppJson.encodeToString(service)
            protector.protect(json).also { check(it != json) }
        }
        context.settingsDataStore.edit { prefs ->
            prefs.remove(PreferencesKeys.LEGACY_DANMAKU_BASE_URL)
            if (encrypted == null) prefs.remove(PreferencesKeys.DANMAKU_SERVICE)
            else prefs[PreferencesKeys.DANMAKU_SERVICE] = encrypted
        }
    }

    override suspend fun reserveAutomaticUpdateCheck(nowMs: Long): Boolean {
        var due = false
        context.settingsDataStore.edit { prefs ->
            val last = prefs[PreferencesKeys.LAST_UPDATE_CHECK]
            due = last == null || nowMs < last || nowMs - last >= 86_400_000L
            if (due) prefs[PreferencesKeys.LAST_UPDATE_CHECK] = nowMs
        }
        return due
    }

    override val danmakuPreferencesFlow: Flow<DanmakuPreferences>
        get() = context.settingsDataStore.data
            .map { it[PreferencesKeys.DANMAKU_PREFERENCES] }
            .distinctUntilChanged()
            .map(::decodeDanmakuPreferences)

    override suspend fun updateDanmakuPreferences(change: DanmakuChange) {
        context.settingsDataStore.edit { prefs ->
            val key = PreferencesKeys.DANMAKU_PREFERENCES
            prefs[key] = encodeDanmakuPreferences(change(decodeDanmakuPreferences(prefs[key])))
        }
    }

    override suspend fun setDisplayAspectMode(value: DisplayAspectMode) {
        context.settingsDataStore.edit { prefs ->
            prefs[PreferencesKeys.DISPLAY_ASPECT_MODE] = value.name
        }
    }

    override val monetColorEnabledFlow: Flow<Boolean> by lazy {
        context.settingsDataStore.data
            .catch { e ->
                if (e is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw e
                }
            }
            .map { prefs -> resolveMonetColorEnabled(prefs[PreferencesKeys.MONET_COLOR_ENABLED]) }
            .distinctUntilChanged()
    }

    override suspend fun monetColorEnabled() =
        resolveMonetColorEnabled(preferences()[PreferencesKeys.MONET_COLOR_ENABLED])

    override suspend fun setMonetColorEnabled(value: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[PreferencesKeys.MONET_COLOR_ENABLED] = value
        }
    }

    private fun Preferences.limit(key: Preferences.Key<Long>, default: Long) =
        this[key]?.takeIf { it > 0L } ?: default

    private suspend fun writeLimit(key: Preferences.Key<Long>, value: Long) {
        context.settingsDataStore.edit { preferences ->
            preferences[key] = value
        }
    }

    override suspend fun librarySortMode(accountKey: String, viewId: String): String? {
        return try {
            val raw = context.settingsDataStore.data.firstOrNull()
                ?.get(PreferencesKeys.LIBRARY_SORT_MODES)
                ?: return null
            decodeLibrarySortModes(raw)[accountKey]?.get(viewId)
        } catch (e: IOException) {
            null
        }
    }

    override suspend fun setLibrarySortMode(accountKey: String, viewId: String, modeName: String) {
        // 读改写必须在 edit{} 的原子事务内完成：读到损坏 blob 回退空 map 时，
        // 只丢排序偏好可再生数据，不能把事务外的旧值整体覆盖掉
        context.settingsDataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.LIBRARY_SORT_MODES]
            preferences[PreferencesKeys.LIBRARY_SORT_MODES] = encodeLibrarySortModes(
                upsertLibrarySortEntry(
                    decodeLibrarySortModes(current.orEmpty()),
                    accountKey = accountKey,
                    viewId = viewId,
                    modeName = modeName,
                ),
            )
        }
    }
}

/** 账号维度键：与 SessionDataStore.accountKey 同格式（normalizeServerUrl::userId） */
fun librarySortAccountKey(serverUrl: String, userId: String): String =
    "${UrlUtil.normalizeServerUrl(serverUrl)}::$userId"

/**
 * 自动连播偏好的读取决策（纯函数，便于单测覆盖缺省回退）：
 * 键不存在（新装/清数据/从未改过）回退默认开启；用户显式存过 false 才关闭，
 * 不能把"没值"误判成"用户关过"。
 */
internal fun resolveAutoPlayNextEnabled(stored: Boolean?): Boolean =
    stored ?: DEFAULT_AUTO_PLAY_NEXT_ENABLED

internal fun resolveMonetColorEnabled(stored: Boolean?): Boolean =
    stored ?: DEFAULT_MONET_COLOR_ENABLED

internal fun encodeLibrarySortModes(map: Map<String, Map<String, String>>): String =
    AppJson.encodeToString(
        map.map { (account, views) ->
            account to views.map { (viewId, mode) -> LibrarySortEntry(viewId, mode) }
        },
    )

internal fun decodeLibrarySortModes(raw: String): Map<String, Map<String, String>> {
    if (raw.isBlank()) return emptyMap()
    return runCatching {
        AppJson.decodeFromString<List<Pair<String, List<LibrarySortEntry>>>>(raw)
            .associate { (account, entries) ->
                account to entries.associate { it.viewId to it.modeName }
            }
    }.onFailure { e ->
        // 损坏 blob 静默回退空 map 会让后续写入看起来"莫名清空"，留下诊断入口
        Logger.w(TAG, "Failed to decode library sort modes, resetting to empty", e)
    }.getOrDefault(emptyMap())
}

/** 写入单条（先删后插刷新 LRU 位置）并执行容量裁剪：账号超限丢最久未写账号，账号内 view 同理 */
internal fun upsertLibrarySortEntry(
    map: Map<String, Map<String, String>>,
    accountKey: String,
    viewId: String,
    modeName: String,
): Map<String, Map<String, String>> {
    val views = (map[accountKey]?.minus(viewId) ?: emptyMap()) + (viewId to modeName)
    val prunedViews = if (views.size <= LIBRARY_SORT_MAX_VIEWS_PER_ACCOUNT) {
        views
    } else {
        views.entries.drop(views.size - LIBRARY_SORT_MAX_VIEWS_PER_ACCOUNT)
            .associate { it.toPair() }
    }
    val next = map - accountKey + (accountKey to prunedViews)
    return if (next.size <= LIBRARY_SORT_MAX_ACCOUNTS) {
        next
    } else {
        next.entries.drop(next.size - LIBRARY_SORT_MAX_ACCOUNTS)
            .associate { it.toPair() }
    }
}

/** 逗号分隔存盘；去空白、去重，保持选择顺序 */
internal fun encodeSourceViewIds(viewIds: List<String>): String =
    viewIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")

internal fun decodeSourceViewIds(raw: String): List<String> =
    raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

/**
 * 多选键与旧单选键的迁移决策（纯函数，便于单测覆盖迁移分支）：
 * - 多选键存在即以它为准——空串是用户显式选过"全部库"，不得回退旧键
 * - 多选键缺失才迁移旧单选值（当作单元素列表）
 * - 两者皆无 → 默认全部库
 */
internal fun resolveFeaturedSourceViewIds(multiRaw: String?, legacyRaw: String?): List<String> {
    if (multiRaw != null) return decodeSourceViewIds(multiRaw)
    val legacy = legacyRaw?.trim().orEmpty()
    return if (legacy.isNotEmpty()) listOf(legacy) else DEFAULT_FEATURED_SOURCE_VIEW_IDS
}

/**
 * 弹幕偏好夹取：所有百分比收进各自区间，屏蔽词去空白、去重、限量。
 * 解码与写入前都调用，保证 UI 与渲染层拿到的一定是合法值。
 */
internal fun clampDanmakuPreferences(preferences: DanmakuPreferences): DanmakuPreferences =
    preferences.copy(
        fontScalePercent = preferences.fontScalePercent
            .coerceIn(DANMAKU_FONT_SCALE_MIN_PERCENT, DANMAKU_FONT_SCALE_MAX_PERCENT),
        densityPercent = preferences.densityPercent
            .coerceIn(DANMAKU_DENSITY_MIN_PERCENT, DANMAKU_DENSITY_MAX_PERCENT),
        opacityPercent = preferences.opacityPercent
            .coerceIn(DANMAKU_OPACITY_MIN_PERCENT, DANMAKU_OPACITY_MAX_PERCENT),
        speedPercent = preferences.speedPercent
            .coerceIn(DANMAKU_SPEED_MIN_PERCENT, DANMAKU_SPEED_MAX_PERCENT),
        displayAreaPercent = preferences.displayAreaPercent
            .coerceIn(DANMAKU_DISPLAY_AREA_MIN_PERCENT, DANMAKU_DISPLAY_AREA_MAX_PERCENT),
        blockedKeywords = preferences.blockedKeywords
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= DANMAKU_BLOCKED_KEYWORD_MAX_LENGTH }
            .distinct()
            .take(DANMAKU_BLOCKED_KEYWORDS_MAX),
    )

internal fun encodeDanmakuPreferences(preferences: DanmakuPreferences): String =
    AppJson.encodeToString(clampDanmakuPreferences(preferences))

/** 损坏 blob 静默回退默认会让"设置莫名重置"无从排查，留一条日志入口 */
internal fun decodeDanmakuPreferences(raw: String?): DanmakuPreferences {
    if (raw.isNullOrBlank()) return DanmakuPreferences()
    return runCatching { AppJson.decodeFromString<DanmakuPreferences>(raw) }
        .map(::clampDanmakuPreferences)
        .onFailure { e ->
            Logger.w(TAG, "Failed to decode danmaku preferences, resetting to default", e)
        }
        .getOrDefault(DanmakuPreferences())
}

/**
 * 设置页可选字幕语言：code 采用 BCP 47 / ISO 639 风格（如 zh-Hans、en、ja）。
 * 展示名用语言本名（endonym），不把所有语言硬译成中文。
 * 匹配时用 Android Locale 解析，兼容 ISO 639-1/2/3 与变体。
 * Emby 服务端 UserConfiguration.SubtitleLanguagePreference 也用此类语言码。
 */
enum class PreferredSubtitleLanguage(
    val code: String,
    val label: String,
    /** ISO 639-2/3 或常见变体，匹配时兜底 */
    val aliases: Set<String> = emptySet(),
) {
    NONE(code = "", label = "不指定"),
    // 不设笼统 "zh/中文"，避免与简繁并列造成重复选项；aliases 仍兼容 chi/zho/zh
    CHINESE_SIMPLIFIED(
        code = "zh-Hans",
        label = "简体中文",
        aliases = setOf("chi", "zho", "zh", "zh-cn", "chs", "zh-hans", "cmn-hans"),
    ),
    CHINESE_TRADITIONAL(
        code = "zh-Hant",
        label = "繁體中文",
        aliases = setOf("cht", "zh-tw", "zh-hk", "zh-hant", "cmn-hant"),
    ),
    ENGLISH(code = "en", label = "English", aliases = setOf("eng")),
    JAPANESE(code = "ja", label = "日本語", aliases = setOf("jpn", "jp")),
    KOREAN(code = "ko", label = "한국어", aliases = setOf("kor", "kr")),
    FRENCH(code = "fr", label = "Français", aliases = setOf("fra", "fre")),
    GERMAN(code = "de", label = "Deutsch", aliases = setOf("deu", "ger")),
    SPANISH(code = "es", label = "Español", aliases = setOf("spa")),
    RUSSIAN(code = "ru", label = "Русский", aliases = setOf("rus")),
    ;

    fun matchesLanguage(language: String?): Boolean {
        if (this == NONE || language.isNullOrBlank()) return false
        val target = normalizeLanguageTag(language)
        val myCode = normalizeLanguageTag(code)
        if (target == myCode || target.startsWith("$myCode-")) return true
        // 别名优先于主语言回退，避免 zh-Hans/zh-Hant 在脚本信息丢失前互相匹配。
        val targetBase = target.substringBefore('-')
        val myBase = myCode.substringBefore('-')
        val aliasesMatch = aliases.any { alias ->
            val a = normalizeLanguageTag(alias)
            if (myBase == "zh" && a == "zh") {
                // “zh” 是历史笼统值，只匹配同样笼统的轨道，不能覆盖明确简繁脚本。
                target == a
            } else {
                target == a || target.startsWith("$a-")
            }
        }
        if (aliasesMatch) return true

        // 主语言前缀匹配，但简繁中文必须保留脚本/地区边界。
        if (targetBase != myBase || myBase.isBlank()) return false
        return myBase != "zh" || chineseVariantsCompatible(target, myCode)
    }

    private fun chineseVariantsCompatible(target: String, preferred: String): Boolean {
        val targetLocale = java.util.Locale.forLanguageTag(target)
        val preferredLocale = java.util.Locale.forLanguageTag(preferred)
        val targetScript = targetLocale.script
        val preferredScript = preferredLocale.script
        if (targetScript.isNotBlank() && preferredScript.isNotBlank()) {
            return targetScript.equals(preferredScript, ignoreCase = true)
        }

        val simplifiedRegions = setOf("CN", "SG", "MY")
        val traditionalRegions = setOf("TW", "HK", "MO")
        if (preferredScript.equals("Hans", ignoreCase = true) &&
            targetLocale.country in traditionalRegions
        ) {
            return false
        }
        if (preferredScript.equals("Hant", ignoreCase = true) &&
            targetLocale.country in simplifiedRegions
        ) {
            return false
        }
        return true
    }

    companion object {
        fun fromCode(code: String?): PreferredSubtitleLanguage {
            val normalized = code?.trim().orEmpty()
            // 历史笼统 "zh" 迁到简体，避免设置页再出现与简繁并列的第三项
            if (normalized == "zh") return CHINESE_SIMPLIFIED
            return entries.firstOrNull { it.code == normalized } ?: NONE
        }

        internal fun normalizeLanguageTag(language: String): String {
            // 用 java.util.Locale 解析 ISO 639/BCP 47，再输出规范化语言标签
            return try {
                val locale = java.util.Locale.forLanguageTag(language)
                val tag = locale.toLanguageTag()
                if (tag == "und" || tag.isBlank()) {
                    language.trim().lowercase().replace('_', '-')
                } else {
                    tag.lowercase()
                }
            } catch (_: Throwable) {
                language.trim().lowercase().replace('_', '-')
            }
        }
    }
}

/** 纯函数：在字幕候选中按偏好语言选中，返回候选下标；无匹配返回 null */
fun selectPreferredSubtitleIndex(
    languages: List<String?>,
    preferredCode: String,
): Int? {
    val preference = PreferredSubtitleLanguage.fromCode(preferredCode)
    if (preference == PreferredSubtitleLanguage.NONE) return null
    return languages.indexOfFirst { preference.matchesLanguage(it) }
        .takeIf { it >= 0 }
}
