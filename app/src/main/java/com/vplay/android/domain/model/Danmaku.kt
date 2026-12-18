/*
 * 创建时间：2026-09-25 11:50:00
 *
 * 弹幕领域模型：与弹弹play 的返回解耦，只保留渲染与展示需要的字段。
 *
 * 时间轴语义：DanmakuItem.timeMs 是相对视频开头的毫秒位置（已应用剧集偏移 shift），
 * 渲染层与播放位置共用同一时间轴，不做二次换算。
 */

package com.vplay.android.domain.model

/** 弹幕出现方式：对应弹弹play 的模式取值（1 普通 / 4 底部 / 5 顶部） */
enum class DanmakuMode {
    Scroll,
    Top,
    Bottom,
}

/** 单条弹幕。[colorArgb] 为 0xFFRRGGBB，已含不透明通道 */
data class DanmakuItem(
    val id: String,
    val timeMs: Long,
    val text: String,
    val mode: DanmakuMode,
    val colorArgb: Int,
)

/** 匹配到的弹幕库位置，用于播放器面板展示「弹幕来自哪一集」 */
data class DanmakuEpisode(
    val episodeId: Long,
    val animeTitle: String,
    val episodeTitle: String,
)

/**
 * 一次弹幕取数请求。
 *
 * 匹配优先级：文件名（最准，与弹弹play 官方客户端的文件名匹配一致）→ 剧名 + 集号回退。
 * 剧集条目缺少剧名/集号时只尝试文件名匹配；两者都拿不到时直接判为无匹配。
 */
data class DanmakuRequest(
    val itemId: String,
    val fileName: String?,
    val fileSizeBytes: Long?,
    val durationSeconds: Long?,
    val title: String,
    val seriesTitle: String?,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    /** 条目年份（Emby `ProductionYear`）：同名不同版本作品的区分信号 */
    val productionYear: Int? = null,
)

/** 弹幕取数结果：渲染层只消费 [Matched]，其余状态用于界面提示 */
sealed interface DanmakuLoadResult {
    /** 匹配成功；[items] 可能为空数组（该集弹幕库存在但没人发过弹幕） */
    data class Matched(val episode: DanmakuEpisode, val items: List<DanmakuItem>) : DanmakuLoadResult

    /** 没有匹配到弹幕库 */
    data object NoMatch : DanmakuLoadResult

    /** 用户未配置弹幕服务 */
    data object NotConfigured : DanmakuLoadResult

    /** 网络或服务端错误；[detail] 只用于日志与面板详情，不直接当作界面主文案 */
    data class Failed(val detail: String) : DanmakuLoadResult
}
