/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 分页响应领域模型：通用泛型包装，用于各类列表接口。
 *
 * 泛型设计：可用于 BaseItem、View、Person 等任何类型的分页结果。
 * totalRecordCount：用于计算总页数（UI 层展示"共 N 项"）。
 */

package com.vplay.android.domain.model

data class ItemsPage<T>(
    val items: List<T>,
    val totalRecordCount: Int
)
