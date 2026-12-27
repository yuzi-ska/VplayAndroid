/*
 * 章节 DTO：ChapterInfo 镜像。
 */

package com.vplay.android.data.emby.dto

import kotlinx.serialization.Serializable

@Serializable
data class ChapterInfoDto(
    val StartPositionTicks: Long? = null,
    val Name: String? = null,
    val ImageTag: String? = null,
    val MarkerType: String? = null,
    val ChapterIndex: Int? = null
)
