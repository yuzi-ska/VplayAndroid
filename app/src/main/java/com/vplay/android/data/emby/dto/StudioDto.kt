/*
 * 创建时间：2026-06-28 14:00:00
 *
 * 制片公司 DTO：对应 Emby BaseItemDto.Studios 数组元素。
 *
 * 为什么单独建 DTO：
 * - 官方 openapi 证实 Studios 是 NameLongIdPair 对象数组（{Name, Id}），不是字符串数组
 * - 之前误声明为 List<String> 导致详情页 JSON 反序列化崩溃（Expected string but got {）
 * - domain 层只需 Name 展示，mapper 提取 Name 转 List<String>，不建 domain Studio 类型
 */

package com.vplay.android.data.emby.dto

import kotlinx.serialization.Serializable

@Serializable
data class StudioDto(
    val Name: String? = null,
)
