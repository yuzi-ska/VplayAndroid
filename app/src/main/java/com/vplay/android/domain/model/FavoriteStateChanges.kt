package com.vplay.android.domain.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 收藏写入确认后递增；保留的列表在再次可见时消费，避免轮询与一次性事件丢失。 */
object FavoriteStateChanges {
    private val revision = MutableStateFlow(0L)
    val version = revision.asStateFlow()

    fun markConfirmed() { revision.update { it + 1 } }
}
