/*
 * 播放列表种子：只保存当前季的剧集元数据，不保存播放源或凭据。
 */

package com.vplay.android.domain.model

data class PlaybackPlaylistSeed(
    val userId: String,
    val seriesId: String,
    val seasonId: String,
    val episodes: List<BaseItem>,
    val currentItemId: String,
) {
    // 集列表按季冻结，切集时 copy 新目标，重组和命令查询共享下标。
    val currentIndex = episodes.indexOfFirst { it.id == currentItemId }
    val currentEpisode: BaseItem? get() = episodes.getOrNull(currentIndex)
}

internal fun createPlaybackPlaylistSeed(
    userId: String,
    currentItem: BaseItem,
    episodes: List<BaseItem>,
    seriesIdOverride: String? = null,
    seasonIdOverride: String? = null,
): PlaybackPlaylistSeed? {
    if (currentItem.type != "Episode") return null

    val seriesId = seriesIdOverride ?: currentItem.seriesId
    val seasonId = seasonIdOverride ?: currentItem.seasonId
    if (userId.isBlank() || seriesId.isNullOrBlank() || seasonId.isNullOrBlank()) return null

    val normalizedEpisodes = normalizePlaybackPlaylistEpisodes(episodes + currentItem)
    if (normalizedEpisodes.size < 2) return null

    return PlaybackPlaylistSeed(
        userId = userId,
        seriesId = seriesId,
        seasonId = seasonId,
        episodes = normalizedEpisodes,
        currentItemId = currentItem.id,
    ).takeIf { it.currentIndex >= 0 }
}

internal fun normalizePlaybackPlaylistEpisodes(
    episodes: List<BaseItem>,
): List<BaseItem> {
    val canonicalEpisodes = linkedMapOf<String, BaseItem>()
    episodes.forEach { episode ->
        if (episode.type != "Episode" || episode.id.isBlank()) return@forEach
        val current = canonicalEpisodes[episode.id]
        if (current == null || episodeCompletenessScore(episode) > episodeCompletenessScore(current)) {
            canonicalEpisodes[episode.id] = episode
        }
    }
    return canonicalEpisodes
        .values
        .sortedWith(
            compareBy<BaseItem> { it.parentIndexNumber ?: Int.MAX_VALUE }
                .thenBy { it.indexNumber ?: Int.MAX_VALUE }
                .thenBy { it.sortName.ifBlank { it.name } }
                .thenBy { it.id },
        )
}

private fun episodeCompletenessScore(item: BaseItem): Int {
    return (item.name.isNotBlank()).compareTo(false) +
        item.imageTags.size +
        (item.parentIndexNumber != null).compareTo(false) +
        (item.indexNumber != null).compareTo(false)
}
