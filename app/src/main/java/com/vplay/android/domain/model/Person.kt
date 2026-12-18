/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 人员领域模型：演员、导演、编剧等。
 *
 * PersonWorkType：用于人员详情页的作品分类筛选。
 * PersonDetail：人员详情页数据，包含作品列表以外的元数据。
 */

package com.vplay.android.domain.model

enum class PersonWorkType {
    Movie,
    Series,
    Episode
}

data class Person(
    val id: String? = null,
    val name: String,
    val role: String? = null,
    val type: String? = null,
    val primaryImageTag: String? = null
)

data class PersonDetail(
    val id: String,
    val name: String,
    val type: String? = null,
    val overview: String = "",
    val productionYear: Int? = null,
    val premiereDate: String? = null,
    val endDate: String? = null,
    val productionLocations: List<String> = emptyList(),
    val imageTags: Map<String, String> = emptyMap(),
    val primaryImageTag: String? = null
)
