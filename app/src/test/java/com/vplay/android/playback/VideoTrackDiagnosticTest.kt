/*
 * 创建时间：2026-09-19 16:08:46
 *
 * 用真实 Media3 轨道快照验证杜比视界阻断条件与 release 视频通路诊断行。
 * 阻断只看设备事实，所以这里注入的是「本机解码器快照」（MIME → 解码器名），不构造 MediaCodecList：
 * 快照为 null 表示探针失败，必须与「快照里没有该 MIME」区分开。
 */

package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import com.vplay.android.domain.playback.DolbyVisionBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTrackDiagnosticTest {

    /** 本机没有任何杜比视界解码器，但声明了 HEVC：快照可用且 DV 键缺失，才是「缺解码组件」。 */
    private val noDvDecoder = mapOf(MimeTypes.VIDEO_H265.lowercase() to listOf("c2.hevc.decoder"))

    private val withDvDecoder = noDvDecoder +
        mapOf(MimeTypes.VIDEO_DOLBY_VISION.lowercase() to listOf("c2.dv.decoder"))

    @Test
    fun blockedDolbyVision_withSelectedVideo_doesNotBlockEvenWithoutDvDecoder() {
        val supportedVideo = trackGroup(MimeTypes.VIDEO_H264, "avc1.640028", selected = true)
        val unsupportedDv = trackGroup(
            MimeTypes.VIDEO_DOLBY_VISION,
            "dvhe.05.06",
            support = C.FORMAT_UNSUPPORTED_SUBTYPE,
        )

        // 不能依赖轨道排列顺序：可播放视频在 DV 前后都应保留播放。
        for (groups in listOf(listOf(supportedVideo, unsupportedDv), listOf(unsupportedDv, supportedVideo))) {
            assertNull(blockedDolbyVision(Tracks(groups), noDvDecoder))
        }
    }

    /**
     * Media3 判这条 DV 轨能解（FORMAT_HANDLED）时绝不阻断，即使快照里没有 video/dolby-vision 解码器：
     * Media3 会把 DV 归到 HEVC 解码器上判能力，而控制器快照与 READY 瞬间「视频组尚未稳定选中」是
     * 实测存在过的中间态——只按「未选中 + 片源有 DV + 快照无 DV 键」判会拦掉本来能播的片源，
     * 且这类错误不可恢复、READY 也抹不掉。
     */
    @Test
    fun blockedDolbyVision_whenMedia3HandlesTheFormat_doesNotBlock() {
        for (support in intArrayOf(C.FORMAT_HANDLED, C.FORMAT_EXCEEDS_CAPABILITIES)) {
            val tracks = Tracks(
                listOf(
                    trackGroup(
                        MimeTypes.VIDEO_DOLBY_VISION,
                        "dvh1.08.06",
                        support = support,
                    ),
                ),
            )

            assertNull(support.toString(), blockedDolbyVision(tracks, noDvDecoder))
        }
    }

    /** 真阳性对照：Media3 自己判能力不支持（真机实测的 1=UNSUPPORTED_SUBTYPE）才阻断。 */
    @Test
    fun blockedDolbyVision_whenMedia3ReportsUnsupported_blocks() {
        for (support in intArrayOf(
            C.FORMAT_UNSUPPORTED_TYPE,
            C.FORMAT_UNSUPPORTED_SUBTYPE,
            C.FORMAT_UNSUPPORTED_DRM,
        )) {
            val tracks = Tracks(
                listOf(
                    trackGroup(
                        MimeTypes.VIDEO_DOLBY_VISION,
                        "dvhe.07.06",
                        support = support,
                    ),
                ),
            )

            assertEquals(
                support.toString(),
                DolbyVisionBlock(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.07.06", 7),
                blockedDolbyVision(tracks, noDvDecoder),
            )
        }
    }

    @Test
    fun blockedDolbyVision_withSelectedTrackInDvGroup_doesNotBlock() {
        val tracks = Tracks(
            listOf(
                Tracks.Group(
                    TrackGroup(
                        Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                            .setCodecs("dvhe.05.06").build(),
                        Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                            .setCodecs("dvh1.08.06").build(),
                    ),
                    false,
                    intArrayOf(C.FORMAT_UNSUPPORTED_SUBTYPE, C.FORMAT_HANDLED),
                    booleanArrayOf(false, true),
                ),
            ),
        )

        assertNull(blockedDolbyVision(tracks, noDvDecoder))
    }

    @Test
    fun blockedDolbyVision_withOnlyAudioSelectedAndNoDvDecoder_blocks() {
        val tracks = Tracks(
            listOf(
                trackGroup(MimeTypes.AUDIO_AAC, selected = true),
                trackGroup(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.05.06", support = C.FORMAT_UNSUPPORTED_SUBTYPE),
            ),
        )

        assertEquals(
            DolbyVisionBlock(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.05.06", 5),
            blockedDolbyVision(tracks, noDvDecoder),
        )
    }

    /**
     * 阻断不按档位放行，按 Media3 的能力判定放行：真机实测被拦的杜比视界轨是
     * `1=FORMAT_UNSUPPORTED_SUBTYPE`，说明 Media3 已把 video/dolby-vision 归到 HEVC 解码器上
     * 逐档判能力，而不是只看 MIME。档位能否脱离 RPU 独立出画面没有一手依据，所以 7/8 这类
     * 双层或 HDR10 兼容档只要被 Media3 判不支持就同样要报，不能退回有声无画没提示；
     * 真按基础层出图的片源会被判支持并选中，走早退分支。
     */
    @Test
    fun blockedDolbyVision_doesNotGateOnProfile() {
        listOf("dvhe.07.06", "dvh1.08.06", "dvhe.01.03", "dvh1.10.07").forEach { codecs ->
            val tracks = Tracks(
                listOf(
                    trackGroup(
                        MimeTypes.VIDEO_DOLBY_VISION,
                        codecs,
                        support = C.FORMAT_UNSUPPORTED_SUBTYPE,
                    ),
                ),
            )

            val block = blockedDolbyVision(tracks, noDvDecoder)

            assertEquals(codecs, block?.codecs)
            assertTrue("档位应从 codec 串解出并进日志: $codecs", (block?.profile ?: 0) > 0)
        }
    }

    @Test
    fun blockedDolbyVision_withoutCodecsStillBlocksAndReportsUnknownProfile() {
        // 容器没写 codecs 串时不能免掉提示，只是档位无从定位
        val tracks = Tracks(
            listOf(
                trackGroup(
                    MimeTypes.VIDEO_DOLBY_VISION,
                    null,
                    support = C.FORMAT_UNSUPPORTED_SUBTYPE,
                ),
            ),
        )

        val block = blockedDolbyVision(tracks, noDvDecoder)

        assertEquals(DolbyVisionBlock(MimeTypes.VIDEO_DOLBY_VISION, null, null), block)
    }

    @Test
    fun blockedDolbyVision_whenDecoderSnapshotIsUnavailable_doesNotBlock() {
        val tracks = Tracks(listOf(trackGroup(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.05.06")))

        // 探测失败时跳过杜比视界阻断判定。
        assertNull(blockedDolbyVision(tracks, null))
    }

    @Test
    fun blockedDolbyVision_withDvDecoderPresent_doesNotBlock() {
        val tracks = Tracks(listOf(trackGroup(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.05.06")))

        // 本机有 DV 解码器却没选中视频轨，是另一个问题，不该报"缺解码组件"
        assertNull(blockedDolbyVision(tracks, withDvDecoder))
    }

    @Test
    fun blockedDolbyVision_withoutDvVideo_doesNotBlock() {
        assertNull(blockedDolbyVision(Tracks.EMPTY, noDvDecoder))
        assertNull(
            blockedDolbyVision(Tracks(listOf(trackGroup(MimeTypes.AUDIO_AAC, selected = true))), noDvDecoder),
        )
    }

    @Test
    fun videoPathDiagnostic_withVideoGroup_namesTracksDecodersAndDisplayHdr() {
        val tracks = Tracks(
            listOf(trackGroup(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.05.06", support = C.FORMAT_UNSUPPORTED_SUBTYPE)),
        )

        val line = videoPathDiagnostic(tracks, display = null, decoders = noDvDecoder)

        assertTrue(line, line.contains("videoSelected=false"))
        assertTrue(line, line.contains("video/dolby-vision(codecs=dvhe.05.06"))
        // support 同时给布尔与带名字的枚举值：「压根不支持」和「超出能力/约束被放弃」是两种不同修法。
        // 真机上被丢弃的杜比视界轨就是 1=UNSUPPORTED_SUBTYPE（不是 0），裸数字会被读错所以带名字。
        assertTrue(line, line.contains("supported=false"))
        assertTrue(line, line.contains("support=1=UNSUPPORTED_SUBTYPE"))
        // 解码器只按片源实际出现的 MIME 问，不枚举整机清单
        assertTrue(line, line.contains("video/dolby-vision=[none]"))
        assertFalse(line, line.contains(MimeTypes.VIDEO_H265))
        assertTrue(line, line.contains("displayHdrTypes=no-display"))
    }

    @Test
    fun videoPathDiagnostic_withoutVideoGroup_listsOtherTracksButStopsShort() {
        val tracks = Tracks(List(8) { trackGroup(MimeTypes.AUDIO_AAC, selected = true) })

        val line = videoPathDiagnostic(tracks, display = null, decoders = noDvDecoder)

        assertTrue(line, line.startsWith("videoSelected=false tracks=[no-video-track-group other="))
        // 整行过长会被 logd 按单条上限截断，丢掉行尾的 displayHdrTypes，所以展开条数要有上限
        val expanded = Regex(Regex.escape(MimeTypes.AUDIO_AAC)).findAll(line).count()
        assertEquals(DIAGNOSTIC_GROUP_LIMIT, expanded)
        assertTrue(line, line.contains("+2 groups omitted"))
        assertTrue(line, line.endsWith("displayHdrTypes=no-display"))
    }

    @Test
    fun videoPathDiagnostic_whenSnapshotUnavailableSaysSoInsteadOfNoDecoder() {
        val tracks = Tracks(listOf(trackGroup(MimeTypes.VIDEO_H264, "avc1.640028")))

        val line = videoPathDiagnostic(tracks, display = null, decoders = null)

        assertTrue(line, line.contains("decoders=[snapshot-unavailable]"))
    }

    private fun trackGroup(
        mimeType: String,
        codecs: String? = null,
        selected: Boolean = false,
        support: Int = C.FORMAT_HANDLED,
    ): Tracks.Group = Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(mimeType).setCodecs(codecs).build()),
        false,
        intArrayOf(support),
        booleanArrayOf(selected),
    )
}
