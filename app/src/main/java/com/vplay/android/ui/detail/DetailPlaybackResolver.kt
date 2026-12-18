/*
 * 创建时间：2026-11-22 14:55:00
 *
 * 详情页季归一化、播放目标决策与单集 UserData 同步纯函数：与 DetailViewModel 状态机拆离，便于独立单测与复用。
 */

package com.vplay.android.ui.detail

import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.UserItemData

internal fun syncEpisodeUserData(
    episodes: List<BaseItem>,
    itemId: String,
    userData: UserItemData?,
): List<BaseItem> {
    if (userData == null || episodes.none { it.id == itemId }) return episodes
    return episodes.map { episode ->
        if (episode.id == itemId) episode.copy(userData = userData) else episode
    }
}

internal data class DetailPlaybackResolution(
    val target: BaseItem?,
    val isResume: Boolean = false,
)

internal fun normalizeDetailSeasons(seasons: List<BaseItem>): List<BaseItem> {
    val uniqueIds = HashSet<String>()
    val uniqueSeasonKeys = HashSet<String>()
    return seasons
        .filter { season ->
            val seasonKey = season.indexNumber?.let { "number:$it" } ?: "id:${season.id}"
            uniqueIds.add(season.id) && uniqueSeasonKeys.add(seasonKey)
        }
        .sortedWith(
            compareBy<BaseItem> { it.indexNumber == null }
                .thenBy { it.indexNumber ?: Int.MAX_VALUE }
                .thenBy { it.sortName.ifBlank { it.name }.lowercase() }
                .thenBy { it.id },
        )
}

internal fun resolveSelectedSeasonId(
    seasons: List<BaseItem>?,
    preferredSeasonId: String?,
): String? {
    return seasons?.firstOrNull { it.id == preferredSeasonId }?.id
        ?: seasons?.firstOrNull()?.id
}

internal fun resolveDetailPlayback(
    item: BaseItem,
    episodes: List<BaseItem>,
    resumeEpisode: BaseItem? = null,
): DetailPlaybackResolution {
    return when (item.type?.lowercase()) {
        "movie", "episode" -> DetailPlaybackResolution(
            target = item,
            isResume = item.hasPlaybackProgress(),
        )
        "series" -> {
            // 1. 当前季内有中断进度的集优先
            val inProgressInSeason = episodes.firstOrNull { it.hasPlaybackProgress() }
            if (inProgressInSeason != null) {
                return DetailPlaybackResolution(target = inProgressInSeason, isResume = true)
            }

            // 2. 服务端 Resume/NextUp 指定的续播集（含 0 进度预播下一集）；
            //    若当前季列表已包含该集，以列表内最新元数据为准，已看且无进度则视为过期
            if (resumeEpisode != null) {
                val resolvedResume = episodes.firstOrNull { it.id == resumeEpisode.id } ?: resumeEpisode
                if (resolvedResume.hasPlaybackProgress() || resolvedResume.userData?.played != true) {
                    return DetailPlaybackResolution(target = resolvedResume, isResume = true)
                }
            }

            // 3. 当前季兜底（离线快照或服务端 NextUp 缺席时）：最后一个已看集之后的第一个未看集
            val lastPlayedIndex = episodes.indexOfLast { it.userData?.played == true }
            if (lastPlayedIndex >= 0) {
                val nextUnplayed = episodes
                    .drop(lastPlayedIndex + 1)
                    .firstOrNull { it.userData?.played != true }
                if (nextUnplayed != null) {
                    return DetailPlaybackResolution(target = nextUnplayed, isResume = true)
                }
            }

            // 4. 全未看或全已看：回退到当前季第一集（非续播态）
            DetailPlaybackResolution(
                target = episodes.firstOrNull() ?: resumeEpisode,
                isResume = false,
            )
        }
        else -> DetailPlaybackResolution(target = null, isResume = false)
    }
}

internal fun resolveDetailPlaybackTarget(
    item: BaseItem,
    episodes: List<BaseItem>,
    resumeEpisode: BaseItem? = null,
): BaseItem? = resolveDetailPlayback(item, episodes, resumeEpisode).target

/**
 * 是否有可续播的中断进度：
 * - playbackPositionTicks > 0 视为真实中断进度；
 * - 仅 playedPercentage > 0 时须尚未标记已播（避免服务端对已看完条目返回 played=true, playedPercentage=100 被误判为未播完）。
 */
internal fun BaseItem.hasPlaybackProgress(): Boolean {
    val userData = userData ?: return false
    if (userData.playbackPositionTicks > 0L) return true
    return !userData.played && (userData.playedPercentage ?: 0.0) > 0.0
}
