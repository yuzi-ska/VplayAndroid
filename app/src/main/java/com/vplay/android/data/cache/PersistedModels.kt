/*
 * 创建时间：2026-07-02 15:30:00
 *
 * 缓存快照模型：domain 模型的 @Serializable 镜像，只在 data/cache 持久化格式中使用。
 *
 * 为什么不直接序列化 domain 模型：
 * - domain 层保持零序列化依赖（分层纪律），缓存格式演进不反向约束领域模型
 * - 禁止存 DTO：DTO 是 Emby 响应形状，字段类型放宽（兼容异构服务端）会破坏本地缓存兼容性
 *
 * 字段与 domain 一一镜像；新增 domain 字段时同步补镜像与映射，否则缓存快照会静默丢字段。
 */

package com.vplay.android.data.cache

import com.vplay.android.core.util.UrlUtil
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.domain.model.View
import kotlinx.serialization.Serializable

@Serializable
data class PersistedUserItemData(
    val playbackPositionTicks: Long = 0,
    val playedPercentage: Double? = null,
    val played: Boolean = false,
    val unplayedItemCount: Int? = null,
    val playCount: Int = 0,
    val lastPlayedDate: String? = null,
    val itemId: String? = null,
    val isFavorite: Boolean = false,
)

@Serializable
data class PersistedPerson(
    val id: String? = null,
    val name: String = "",
    val role: String? = null,
    val type: String? = null,
    val primaryImageTag: String? = null,
)

@Serializable
data class PersistedChapter(
    val startPositionTicks: Long = 0,
    val name: String? = null,
    val imageTag: String? = null,
    val chapterIndex: Int = 0,
    val markerType: String? = null,
)

@Serializable
data class PersistedBaseItem(
    val id: String = "",
    val name: String = "",
    val type: String? = null,
    val sortName: String = "",
    val collectionType: String? = null,
    val dateCreated: String = "",
    val dateLastSaved: String = "",
    val seriesId: String? = null,
    val seriesPrimaryImageTag: String? = null,
    val seasonId: String? = null,
    val parentBackdropItemId: String? = null,
    val parentLogoItemId: String? = null,
    val productionYear: Int? = null,
    val overview: String = "",
    val communityRating: Double? = null,
    val officialRating: String? = null,
    val imageTags: Map<String, String> = emptyMap(),
    val backdropImageTags: List<String> = emptyList(),
    val parentBackdropImageTags: List<String> = emptyList(),
    val parentLogoImageTag: String? = null,
    val seriesName: String? = null,
    val parentIndexNumber: Int? = null,
    val indexNumber: Int? = null,
    val runTimeTicks: Long? = null,
    val childCount: Int? = null,
    val recursiveItemCount: Int? = null,
    val seasonCount: Int? = null,
    val people: List<PersistedPerson> = emptyList(),
    val chapters: List<PersistedChapter> = emptyList(),
    val userData: PersistedUserItemData? = null,
    val genres: List<String> = emptyList(),
    val studios: List<String> = emptyList(),
    val primaryImageAspectRatio: Double? = null,
)

@Serializable
data class PersistedView(
    val id: String = "",
    val name: String = "",
    val collectionType: String? = null,
    val imageTags: Map<String, String> = emptyMap(),
    val backdropImageTags: List<String> = emptyList(),
    val primaryImageTag: String? = null,
)

// region 快照容器（缓存 key 对应的顶层类型）

/** 首页快照：latestByView 只保存已加载成功的库分区 */
@Serializable
data class PersistedHomeSnapshot(
    // 快照归属账号：恢复时同时校验服务器和用户，跨服务器同 userId 也不得复用。
    val userId: String = "",
    val serverUrl: String = "",
    val views: List<PersistedView> = emptyList(),
    val continueWatching: List<PersistedBaseItem> = emptyList(),
    val latestItems: List<PersistedBaseItem> = emptyList(),
    val featuredItems: List<PersistedBaseItem> = emptyList(),
    val latestByView: Map<String, List<PersistedBaseItem>> = emptyMap(),
)

@Serializable
data class PersistedLibraryViews(
    val userId: String = "",
    val serverUrl: String = "",
    val views: List<PersistedView> = emptyList(),
)

/** 媒体库单库快照：只缓存第一页，翻页数据不落盘。items 为过滤后的展示条目，nextStartIndex 为服务器分页游标 */
@Serializable
data class PersistedLibraryPage(
    val userId: String = "",
    val serverUrl: String = "",
    val items: List<PersistedBaseItem> = emptyList(),
    val totalRecordCount: Int = 0,
    val nextStartIndex: Int = 0,
)

@Serializable
data class PersistedDetailSnapshot(
    val userId: String = "",
    val serverUrl: String = "",
    val item: PersistedBaseItem,
    val people: List<PersistedPerson> = emptyList(),
    val similar: List<PersistedBaseItem> = emptyList(),
    val seasons: List<PersistedBaseItem>? = null,
    val episodes: List<PersistedBaseItem> = emptyList(),
    val selectedSeasonId: String? = null,
    val resumeEpisode: PersistedBaseItem? = null,
    val parentSeriesId: String? = null,
    val parentSeriesName: String? = null,
)

@Serializable
data class PersistedFavoritesSnapshot(
    val userId: String = "",
    val serverUrl: String = "",
    val items: List<PersistedBaseItem> = emptyList(),
)

// endregion

// region Domain → Persisted

fun UserItemData.toPersisted(): PersistedUserItemData = PersistedUserItemData(
    playbackPositionTicks = playbackPositionTicks,
    playedPercentage = playedPercentage,
    played = played,
    unplayedItemCount = unplayedItemCount,
    playCount = playCount,
    lastPlayedDate = lastPlayedDate,
    itemId = itemId,
    isFavorite = isFavorite,
)

fun Person.toPersisted(): PersistedPerson = PersistedPerson(
    id = id,
    name = name,
    role = role,
    type = type,
    primaryImageTag = primaryImageTag,
)

fun Chapter.toPersisted(): PersistedChapter = PersistedChapter(
    startPositionTicks = startPositionTicks,
    name = name,
    imageTag = imageTag,
    chapterIndex = chapterIndex,
    markerType = markerType,
)

fun BaseItem.toPersisted(): PersistedBaseItem = PersistedBaseItem(
    id = id,
    name = name,
    type = type,
    sortName = sortName,
    collectionType = collectionType,
    dateCreated = dateCreated,
    dateLastSaved = dateLastSaved,
    seriesId = seriesId,
    seriesPrimaryImageTag = seriesPrimaryImageTag,
    seasonId = seasonId,
    parentBackdropItemId = parentBackdropItemId,
    parentLogoItemId = parentLogoItemId,
    productionYear = productionYear,
    overview = overview,
    communityRating = communityRating,
    officialRating = officialRating,
    imageTags = imageTags,
    backdropImageTags = backdropImageTags,
    parentBackdropImageTags = parentBackdropImageTags,
    parentLogoImageTag = parentLogoImageTag,
    seriesName = seriesName,
    parentIndexNumber = parentIndexNumber,
    indexNumber = indexNumber,
    runTimeTicks = runTimeTicks,
    childCount = childCount,
    recursiveItemCount = recursiveItemCount,
    seasonCount = seasonCount,
    people = people.map { it.toPersisted() },
    chapters = chapters.map { it.toPersisted() },
    userData = userData?.toPersisted(),
    genres = genres,
    studios = studios,
    primaryImageAspectRatio = primaryImageAspectRatio,
)

fun View.toPersisted(): PersistedView = PersistedView(
    id = id,
    name = name,
    collectionType = collectionType,
    imageTags = imageTags,
    backdropImageTags = backdropImageTags,
    primaryImageTag = primaryImageTag,
)

fun List<BaseItem>.toPersistedItems(): List<PersistedBaseItem> = map { it.toPersisted() }

fun List<View>.toPersistedViews(): List<PersistedView> = map { it.toPersisted() }

// endregion

// region Persisted → Domain

fun PersistedUserItemData.toDomain(): UserItemData = UserItemData(
    playbackPositionTicks = playbackPositionTicks,
    playedPercentage = playedPercentage,
    played = played,
    unplayedItemCount = unplayedItemCount,
    playCount = playCount,
    lastPlayedDate = lastPlayedDate,
    itemId = itemId,
    isFavorite = isFavorite,
)

fun PersistedPerson.toDomain(): Person = Person(
    id = id,
    name = name,
    role = role,
    type = type,
    primaryImageTag = primaryImageTag,
)

fun PersistedChapter.toDomain(): Chapter = Chapter(
    startPositionTicks = startPositionTicks,
    name = name,
    imageTag = imageTag,
    chapterIndex = chapterIndex,
    markerType = markerType,
)

fun PersistedBaseItem.toDomain(): BaseItem = BaseItem(
    id = id,
    name = name,
    type = type,
    sortName = sortName,
    collectionType = collectionType,
    dateCreated = dateCreated,
    dateLastSaved = dateLastSaved,
    seriesId = seriesId,
    seriesPrimaryImageTag = seriesPrimaryImageTag,
    seasonId = seasonId,
    parentBackdropItemId = parentBackdropItemId,
    parentLogoItemId = parentLogoItemId,
    productionYear = productionYear,
    overview = overview,
    communityRating = communityRating,
    officialRating = officialRating,
    imageTags = imageTags,
    backdropImageTags = backdropImageTags,
    parentBackdropImageTags = parentBackdropImageTags,
    parentLogoImageTag = parentLogoImageTag,
    seriesName = seriesName,
    parentIndexNumber = parentIndexNumber,
    indexNumber = indexNumber,
    runTimeTicks = runTimeTicks,
    childCount = childCount,
    recursiveItemCount = recursiveItemCount,
    seasonCount = seasonCount,
    people = people.map { it.toDomain() },
    chapters = chapters.map { it.toDomain() },
    userData = userData?.toDomain(),
    genres = genres,
    studios = studios,
    primaryImageAspectRatio = primaryImageAspectRatio,
)

fun PersistedView.toDomain(): View = View(
    id = id,
    name = name,
    collectionType = collectionType,
    imageTags = imageTags,
    backdropImageTags = backdropImageTags,
    primaryImageTag = primaryImageTag,
)

fun List<PersistedBaseItem>.toDomainItems(): List<BaseItem> = map { it.toDomain() }

fun List<PersistedView>.toDomainViews(): List<View> = map { it.toDomain() }

// endregion

/** 旧快照缺少服务器归属时直接弃用，避免不同 Emby 服务器的同 ID 账号串用内容。 */
internal fun snapshotBelongsToSession(
    snapshotUserId: String,
    snapshotServerUrl: String,
    session: EmbySession,
): Boolean {
    return snapshotUserId == session.userId &&
        snapshotServerUrl == UrlUtil.normalizeServerUrl(session.serverUrl)
}

internal fun snapshotServerUrl(session: EmbySession): String = UrlUtil.normalizeServerUrl(session.serverUrl)
