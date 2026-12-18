/*
 * 创建时间：2026-09-10 12:00:00
 *
 * 自动连播目标解析：从真实 Emby 元数据里选出一集可自动播放的下一集，
 * 并把目标季完整列表一并带回，供上层原子替换播放列表种子。
 *
 * 规则边界（与元数据歧义相关的保守策略，宁可不播也不跳错集）：
 * - 先在已加载的当前季列表里找下一集，季内能确定目标时不依赖全剧目录；
 * - 同季出现重复 IndexNumber 视为歧义目录，整季拒绝猜测（多部分一集/错刮常见）；
 * - 特别篇季（ParentIndexNumber < 1）留在自己季内，不隐式桥接进第一个正常季；
 * - 跨季只认比当前季号大且集号无歧义的季，取该季第一集，空季与歧义季跳过；
 * - 当前集没有季号时只按服务端返回的目录顺序取下一条，不用标题文本造顺序。
 */

package com.vplay.android.domain.playback

import com.vplay.android.domain.model.BaseItem

/** 自动连播目标：[episode] 是要播的一集，[seasonEpisodes] 是它所在季的完整有序列表 */
data class AutoNextTarget(
    val episode: BaseItem,
    val seasonEpisodes: List<BaseItem>,
)

/**
 * 解析下一集目标。
 *
 * @param current 刚播完的条目，必须是非空 Episode 元数据
 * @param currentSeasonEpisodes 当前季播放列表（种子里的剧集）；可为空
 * @param seriesEpisodes 全剧分集目录（不带 SeasonId 的 Shows/Episodes 结果，已按服务端顺序）
 * @return 目标一集与它所在季的列表；无目标、目录歧义或非 Episode 时返回 null
 */
fun resolveNextAutoEpisode(
    current: BaseItem,
    currentSeasonEpisodes: List<BaseItem>?,
    seriesEpisodes: List<BaseItem>,
): AutoNextTarget? {
    if (!current.isEpisodeItem) return null

    val currentSeason = deduplicateById(currentSeasonEpisodes.orEmpty())
    val currentSeasonIndex = currentSeason.indexOfFirst { it.id == current.id }
    if (currentSeasonIndex >= 0) {
        targetFromSeason(currentSeason, currentSeasonIndex + 1)?.let { return it }

        val currentSeasonNumber = current.parentIndexNumber
        // 特别篇（季号存在但 < 1）到季末就停，不把它当进正片的跳板
        if (currentSeasonNumber != null && currentSeasonNumber < 1) return null
    }

    val catalog = deduplicateById(seriesEpisodes)
    if (catalog.isEmpty()) return null

    val currentCatalogIndex = catalog.indexOfFirst { it.id == current.id }
    val catalogCurrentEpisode = if (currentCatalogIndex >= 0) catalog[currentCatalogIndex] else null
    val currentNumber = catalogCurrentEpisode?.parentIndexNumber ?: current.parentIndexNumber

    if (currentNumber == null) {
        // 没有季号就没有可靠的跨季顺序，只认服务端目录里的下一条
        return if (currentCatalogIndex >= 0) targetFromSeason(catalog, currentCatalogIndex + 1) else null
    }
    if (currentNumber < 1) return null

    val catalogCurrentSeason = catalog.filter { it.parentIndexNumber == currentNumber }
    val catalogCurrentIndex = catalogCurrentSeason.indexOfFirst { it.id == current.id }
    if (catalogCurrentIndex >= 0) {
        targetFromSeason(catalogCurrentSeason, catalogCurrentIndex + 1)?.let { return it }
    }
    if (hasAmbiguousEpisodeNumber(catalogCurrentSeason)) return null

    val laterSeasonNumbers = catalog.mapNotNull { it.parentIndexNumber }
        .filter { it > currentNumber }
        .distinct()
        .sorted()
    for (number in laterSeasonNumbers) {
        val laterSeason = catalog.filter { it.parentIndexNumber == number }
        targetFromSeason(laterSeason, 0)?.let { return it }
    }
    return null
}

/** 条目是否为剧集单集；大小写不敏感，服务端偶发返回 "episode" */
private val BaseItem.isEpisodeItem: Boolean
    get() = type?.equals("Episode", ignoreCase = true) == true

private fun targetFromSeason(
    episodes: List<BaseItem>,
    index: Int,
): AutoNextTarget? {
    val target = episodes.getOrNull(index) ?: return null
    if (hasAmbiguousEpisodeNumber(episodes)) return null
    return AutoNextTarget(episode = target, seasonEpisodes = episodes)
}

/** 同季重复集号（含多部分一集错刮）会让"下一集"失去唯一定义 */
private fun hasAmbiguousEpisodeNumber(episodes: List<BaseItem>): Boolean {
    val seen = HashSet<Int>()
    return episodes.any { episode ->
        val number = episode.indexNumber ?: return@any false
        !seen.add(number)
    }
}

/** 目录按 id 去重并保留首次出现的顺序；id 为空的条目不可信，直接丢弃 */
private fun deduplicateById(episodes: List<BaseItem>): List<BaseItem> {
    val seen = HashSet<String>()
    return episodes.filter { it.id.isNotBlank() && seen.add(it.id) }
}
