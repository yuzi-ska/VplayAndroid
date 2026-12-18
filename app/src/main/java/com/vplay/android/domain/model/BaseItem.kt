/*
 * 创建时间：2026-06-21 12:00:00
 *
 * Emby 媒体项领域模型：UI 友好的非空设计，DTO nullable 字段在映射时提供默认值。
 *
 * 字段策略：桌面端用到的字段全部迁移，未用到的暂时不添加（按需扩展）。
 * 空值处理：服务端返回 null 的字段在 toDomain 时映射为默认值（空字符串、0、空列表等）。
 */

package com.vplay.android.domain.model

data class BaseItem(
    val id: String,
    val name: String,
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
    val people: List<Person> = emptyList(),
    val chapters: List<Chapter> = emptyList(),
    val userData: UserItemData? = null,
    val genres: List<String> = emptyList(),
    val studios: List<String> = emptyList(),
    val primaryImageAspectRatio: Double? = null,
)

/** 已看完从头播放，缺少精确位置时使用服务端百分比。 */
internal fun resolvePlaybackPositionTicks(item: BaseItem): Long {
    val data = item.userData ?: return 0L
    val duration = item.runTimeTicks?.takeIf { it > 0L }
    val position = data.playbackPositionTicks
    if (position > 0L) return if (duration != null && position >= duration) 0L else position
    // 重看时 Emby 可能同时保留已看标记和新断点，只有百分比时才按已看状态排除。
    if (data.played) return 0L
    val percent = data.playedPercentage ?: return 0L
    if (duration == null || percent <= 0.0 || percent >= 100.0) return 0L
    return (duration * percent / 100.0).toLong()
}
