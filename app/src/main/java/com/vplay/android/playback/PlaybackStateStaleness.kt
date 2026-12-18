/*
 * 创建时间：2026-09-18 12:00:00
 *
 * 播放状态脏版本源：Emby 侧 resume/played 因播放上报而变化的进程内计数器。
 *
 * 为什么是版本流而不是一次性取标：Stop 上报是 fire-and-forget 的阻塞 HTTP，通常晚于
 * 退出播放页时的 popBackStack（首页下一帧就重新组合），返回首页那一刻取标会读到旧值；
 * StateFlow 能对晚到的订阅者重放最新值，消费方只记"已见过的版本"，因此既不漏也不重复刷。
 *
 * 打标时机只有一处：/Sessions/Playing/Stopped 上报成功之后（见 PlaybackCoordinator.reportStop）。
 * Start、3s 心跳、Seek/Pause/倍率上报都不打标，否则连播每集都会把首页重拉一遍。
 * 版本只单调递增、不清零：切号/登出已有 resetForAccount()+load() 兜底，清零反而会让
 * "版本前进才刷"的判定失准。
 */

package com.vplay.android.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object PlaybackStateStaleness {

    private val _version = MutableStateFlow(0L)

    /** 服务器播放状态已变更的次数；消费方自行记录已见过的版本做去重。 */
    val version: StateFlow<Long> = _version.asStateFlow()

    fun markStoppedReported() {
        _version.update { it + 1L }
    }
}
