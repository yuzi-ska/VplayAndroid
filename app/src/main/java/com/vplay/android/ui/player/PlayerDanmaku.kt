/*
 * 创建时间：2026-09-25 14:05:00
 *
 * 播放器弹幕状态与取数请求构造。
 *
 * 状态机覆盖面板需要展示的全部情形；请求构造是纯函数，从播放会话与媒体条目
 * 拼出弹幕匹配需要的信息（文件名/大小/时长/剧名/季集号），便于 JVM 单测。
 */

package com.vplay.android.ui.player

import com.vplay.android.core.util.TicksUtil
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.DanmakuEpisode
import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuLoadResult
import com.vplay.android.domain.model.DanmakuRequest
import com.vplay.android.domain.model.PlaybackSession

sealed interface DanmakuUiState {
    /** 开关关闭：不请求、不渲染（已加载条目仍留在内存，重新打开立即可用） */
    data object Disabled : DanmakuUiState

    data object NotConfigured : DanmakuUiState
    data object Loading : DanmakuUiState

    /** 匹配成功；[items] 为空表示该集弹幕库存在但没人发过弹幕 */
    data class Ready(val episode: DanmakuEpisode, val items: List<DanmakuItem>) : DanmakuUiState

    /** 文件名与剧名两级匹配都没命中 */
    data object NoMatch : DanmakuUiState

    /** 请求失败；[detail] 只进面板详情行与日志，不作主文案 */
    data class Failed(val detail: String) : DanmakuUiState
}

/**
 * 取数请求：文件名/大小来自实际播放的媒体源，时长取条目 RunTimeTicks，
 * 剧名与季集号用于文件名匹配失败后的回退。
 */
internal fun buildDanmakuRequest(
    item: BaseItem?,
    playbackSession: PlaybackSession,
    itemId: String,
): DanmakuRequest {
    val durationSeconds = item?.runTimeTicks
        ?.let { TicksUtil.ticksToMs(it) / 1000L }
        ?.takeIf { it > 0L }
    return DanmakuRequest(
        itemId = itemId,
        fileName = playbackSession.fileName,
        fileSizeBytes = playbackSession.fileSizeBytes,
        durationSeconds = durationSeconds,
        title = item?.name.orEmpty(),
        seriesTitle = item?.seriesName?.takeIf { it.isNotBlank() },
        seasonNumber = item?.parentIndexNumber,
        episodeNumber = item?.indexNumber,
        productionYear = item?.productionYear,
    )
}

/** 数据层结果 → 播放器 UI 状态。`Failed.detail` 是技术文案（非本地化通道），由取数层保证脱敏 */
internal fun DanmakuLoadResult.toUiState(): DanmakuUiState = when (this) {
    is DanmakuLoadResult.Matched -> DanmakuUiState.Ready(episode = episode, items = items)
    DanmakuLoadResult.NoMatch -> DanmakuUiState.NoMatch
    DanmakuLoadResult.NotConfigured -> DanmakuUiState.NotConfigured
    is DanmakuLoadResult.Failed -> DanmakuUiState.Failed(detail = detail)
}
