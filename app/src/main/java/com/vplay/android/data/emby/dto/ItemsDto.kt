/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 通用列表响应 DTO：ItemsResponse<T> 泛型包装。
 *
 * 泛型设计：可用于 BaseItemDto、ViewDto、PersonDto 等任何类型。
 */

package com.vplay.android.data.emby.dto

import kotlinx.serialization.Serializable

@Serializable
data class ItemsResponseDto<T>(
    val Items: List<T>? = null,
    val TotalRecordCount: Int? = null
)

@Serializable
data class BaseItemDto(
    val Id: String? = null,
    val Name: String? = null,
    val Type: String? = null,
    val SortName: String? = null,
    val CollectionType: String? = null,
    val DateCreated: String? = null,
    val DateLastSaved: String? = null,
    val SeriesId: String? = null,
    val SeriesPrimaryImageTag: String? = null,
    val SeasonId: String? = null,
    val ParentBackdropItemId: String? = null,
    val ParentLogoItemId: String? = null,
    val ProductionYear: Int? = null,
    val Overview: String? = null,
    val CommunityRating: Double? = null,
    val OfficialRating: String? = null,
    val ImageTags: Map<String, String>? = null,
    val BackdropImageTags: List<String>? = null,
    val ParentBackdropImageTags: List<String>? = null,
    val ParentLogoImageTag: String? = null,
    val SeriesName: String? = null,
    val ParentIndexNumber: Int? = null,
    val IndexNumber: Int? = null,
    val RunTimeTicks: Long? = null,
    val ChildCount: Int? = null,
    val RecursiveItemCount: Int? = null,
    val SeasonCount: Int? = null,
    val People: List<PersonDto>? = null,
    val Chapters: List<ChapterInfoDto>? = null,
    val UserData: EmbyItemUserDataDto? = null,
    val Genres: List<String>? = null,
    val Studios: List<StudioDto>? = null,
    val PremiereDate: String? = null,
    val EndDate: String? = null,
    val ProductionLocations: List<String>? = null,
    val PrimaryImageTag: String? = null,
    // 官方 Fields=PrimaryImageAspectRatio 返回，宽/高比值，客户端用它算海报动态宽高比
    val PrimaryImageAspectRatio: Double? = null,
)

@Serializable
data class ViewDto(
    val Id: String? = null,
    val Name: String? = null,
    val CollectionType: String? = null,
    val ImageTags: Map<String, String>? = null,
    val BackdropImageTags: List<String>? = null,
    val PrimaryImageTag: String? = null,
)

@Serializable
data class PersonDto(
    val Id: String? = null,
    val Name: String? = null,
    val Role: String? = null,
    val Type: String? = null,
    val PrimaryImageTag: String? = null
)
