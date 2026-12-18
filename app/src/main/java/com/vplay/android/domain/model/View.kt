/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 媒体库视图领域模型：用户的媒体库（电影、电视、音乐等）。
 *
 * collectionType 语义：标识视图类型（"movies"、"tvshows"、"music" 等），UI 层根据类型展示不同布局。
 */

package com.vplay.android.domain.model

data class View(
    val id: String,
    val name: String,
    val collectionType: String? = null,
    val imageTags: Map<String, String> = emptyMap(),
    val backdropImageTags: List<String> = emptyList(),
    val primaryImageTag: String? = null,
)
