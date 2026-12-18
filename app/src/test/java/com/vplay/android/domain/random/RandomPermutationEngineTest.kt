/*
 * 创建时间：2026-08-12 17:00:00
 *
 * 随机排列引擎测试：确认种子化 Fisher-Yates 的可复现性、一轮不重复与边界行为。
 */

package com.vplay.android.domain.random

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RandomPermutationEngineTest {

    private val engine = FisherYatesPermutationEngine()

    @Test
    fun sameSeed_sameItemCount_producesSamePermutation() {
        val first = engine.create(50, seed = 123456L)
        val second = engine.create(50, seed = 123456L)

        assertTrue(first.contentEquals(second))
    }

    @Test
    fun differentSeed_producesDifferentPermutation() {
        val first = engine.create(50, seed = 111L)
        val second = engine.create(50, seed = 222L)

        assertNotEquals(first.toList(), second.toList())
    }

    @Test
    fun permutation_isValidShuffleOfAllIndices() {
        val itemCount = 100
        val permutation = engine.create(itemCount, seed = 42L)

        // 一轮不重复：排序后必须是 [0, itemCount) 的完整集合
        assertEquals((0 until itemCount).toList(), permutation.sorted())
    }

    @Test
    fun zeroItemCount_returnsEmpty() {
        val permutation = engine.create(0, seed = 7L)

        assertEquals(0, permutation.size)
    }

    @Test
    fun singleItemCount_returnsIdentity() {
        val permutation = engine.create(1, seed = 7L)

        assertEquals(1, permutation.size)
        assertEquals(0, permutation[0])
    }

    @Test
    fun largeItemCount_keepsPermutationComplete() {
        val itemCount = 10_000
        val permutation = engine.create(itemCount, seed = 999L)

        assertEquals(itemCount, permutation.size)
        assertEquals((0 until itemCount).toList(), permutation.sorted())
    }

    @Test
    fun negativeItemCount_throws() {
        assertThrows(IllegalArgumentException::class.java) {
            engine.create(-1, seed = 1L)
        }
    }
}
