/*
 * 创建时间：2026-08-12 16:00:00
 *
 * 种子化随机排列引擎：随机排序与随机播放共用同一底层算法，
 * 但由调用方各自持有独立 seed 与排列（播放会话管队列位置，排序会话管展示位置）。
 *
 * 为什么不用服务端 SortBy=Random 做稳定排列：
 * Emby/Jellyfin 的 Random 排序每次请求都重新随机（Jellyfin RandomComparer 每次比较
 * 生成新 GUID），配合 StartIndex 分页必然跨页重复/遗漏。因此稳定排列必须在本端
 * 用固定 seed 洗牌 ID 索引，之后按排列切片回查，保证一轮不重复、翻页顺序稳定。
 */

package com.vplay.android.domain.random

interface RandomPermutationEngine {
    /**
     * 生成 [0, itemCount) 的一个随机排列。
     * 相同 itemCount + 相同 seed 必得相同排列，用于会话恢复与稳定分页。
     */
    fun create(itemCount: Int, seed: Long): IntArray
}

/**
 * 标准 Fisher-Yates（从后往前交换）：一次遍历完成洗牌，O(N) 建排列。
 * seed 化随机源保证同一会话可恢复相同顺序；播放/排序各自换新 seed 即重新随机。
 */
class FisherYatesPermutationEngine : RandomPermutationEngine {

    override fun create(itemCount: Int, seed: Long): IntArray {
        require(itemCount >= 0) { "itemCount must be non-negative, got $itemCount" }

        val permutation = IntArray(itemCount) { it }
        val random = kotlin.random.Random(seed)

        for (i in permutation.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val temp = permutation[i]
            permutation[i] = permutation[j]
            permutation[j] = temp
        }

        return permutation
    }
}
