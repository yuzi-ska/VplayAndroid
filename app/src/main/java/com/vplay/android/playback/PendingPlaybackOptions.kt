/*
 * 创建时间：2026-07-19 00:00:00
 *
 * 详情页起播前选中的轨/源，由 Player 消费后清空。
 * 不用路由 query 传参，避免扩展 Routes 与 URL 编码复杂度。
 */

package com.vplay.android.playback

object PendingPlaybackOptions {
    @Volatile
    private var mediaSourceId: String? = null

    @Volatile
    private var audioIndex: Int? = null

    @Volatile
    private var subtitleIndex: Int? = null

    fun set(
        mediaSourceId: String? = null,
        audioIndex: Int? = null,
        subtitleIndex: Int? = null,
    ) {
        this.mediaSourceId = mediaSourceId
        this.audioIndex = audioIndex
        this.subtitleIndex = subtitleIndex
    }

    fun take(): Options {
        val options = Options(
            mediaSourceId = mediaSourceId,
            audioIndex = audioIndex,
            subtitleIndex = subtitleIndex,
        )
        mediaSourceId = null
        audioIndex = null
        subtitleIndex = null
        return options
    }

    data class Options(
        val mediaSourceId: String?,
        val audioIndex: Int?,
        val subtitleIndex: Int?,
    )
}
