package com.vplay.android.playback

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class BlurayLpcmTest {
    private fun packet(assignment: Int, depth: Int, samples: ByteArray): ByteArray =
        byteArrayOf((samples.size shr 8).toByte(), samples.size.toByte(),
            ((assignment shl 4) or 1).toByte(), (depth shl 6).toByte()) + samples

    @Test fun stereo24BitPreservesAllBitsAndSwapsByteOrder() {
        val result = BlurayLpcm.normalize(packet(3, 3, byteArrayOf(1, 2, 3, -1, -2, -3)))
        assertEquals(24, result.validBits)
        assertEquals(2, result.channels)
        assertEquals(48000, result.sampleRate)
        assertArrayEquals(byteArrayOf(3, 2, 1, -3, -2, -1), result.bytes)
    }

    @Test fun monoDropsOnlyPaddingChannel() {
        val result = BlurayLpcm.normalize(packet(1, 1, byteArrayOf(1, 2, 99, 98)))
        assertEquals(1, result.channels)
        assertArrayEquals(byteArrayOf(2, 1), result.bytes)
    }

    @Test fun surround51MovesLfeBeforeSurroundChannels() {
        val source = (1..6).flatMap { listOf(0.toByte(), it.toByte()) }.toByteArray()
        val result = BlurayLpcm.normalize(packet(9, 1, source))
        assertArrayEquals(byteArrayOf(1, 0, 2, 0, 3, 0, 6, 0, 4, 0, 5, 0), result.bytes)
    }

    @Test fun sevenPointZeroPadsLfeWithoutRelabellingASpeaker() {
        val source = (1..8).flatMap { listOf(0.toByte(), it.toByte()) }.toByteArray()
        val result = BlurayLpcm.normalize(packet(10, 1, source))
        assertEquals(8, result.channels)
        assertArrayEquals(byteArrayOf(1, 0, 2, 0, 3, 0, 0, 0, 5, 0, 6, 0, 4, 0, 7, 0), result.bytes)
    }

    @Test fun twentyBitSamplesKeepValidBitsIn24BitStorage() {
        val result = BlurayLpcm.normalize(packet(3, 2, byteArrayOf(0x12, 0x34, 0x50, -1, -1, -16)))
        assertEquals(20, result.validBits)
        assertEquals(24, result.storageBits)
        assertArrayEquals(byteArrayOf(0x50, 0x34, 0x12, -16, -1, -1), result.bytes)
    }

    @Test(expected = IOException::class) fun truncatedSampleFrameFails() {
        BlurayLpcm.normalize(packet(3, 3, byteArrayOf(1, 2, 3, 4, 5)))
    }

    @Test(expected = IOException::class) fun reservedChannelAssignmentFails() {
        BlurayLpcm.normalize(packet(2, 1, byteArrayOf(1, 2, 3, 4)))
    }
}
