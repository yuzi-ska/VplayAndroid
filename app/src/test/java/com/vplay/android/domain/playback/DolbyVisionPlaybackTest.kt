/*
 * 创建时间：2026-09-19 00:35:00
 *
 * 杜比视界 codec 串档位解析测试：解析结果只进 `Video path` / `Dolby Vision blocked` 日志用于定位片源，
 * 不参与「这台设备能不能出画面」的判定（判定见 VideoTrackDiagnosticTest）。解错档位会把定位信息
 * 指到别的片上去，所以非 DV 串、缺档位段、大小写与空白都要覆盖。
 */

package com.vplay.android.domain.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class DolbyVisionPlaybackTest {

    @Test
    fun profile_parsesMedia3DolbyVisionCodecString() {
        assertEquals(5, dolbyVisionProfileFromCodecString("dvhe.05.06"))
        assertEquals(8, dolbyVisionProfileFromCodecString("dvh1.08.06"))
        assertEquals(7, dolbyVisionProfileFromCodecString("DVHE.07.06"))
        assertEquals(9, dolbyVisionProfileFromCodecString(" dvhe.09.06 "))
    }

    @Test
    fun profile_parsesLevelAndCompatSegmentsAfterProfile() {
        // 双层片源的 codec 串会续写 BL/EL 段（dovi_convert 风格），档位仍是第二段
        assertEquals(1, dolbyVisionProfileFromCodecString("dvhe.01.03.01.07.06.02.09"))
    }

    @Test
    fun profile_returnsNullForNonDolbyVisionOrMalformed() {
        // 普通 HEVC/H.264 串不能被误判成杜比视界
        assertEquals(null, dolbyVisionProfileFromCodecString("hev1.2.4.L153.B0"))
        assertEquals(null, dolbyVisionProfileFromCodecString("hvc1.2.4.L153.B0"))
        assertEquals(null, dolbyVisionProfileFromCodecString(null))
        assertEquals(null, dolbyVisionProfileFromCodecString(""))
        // 缺 profile 段 / profile 非数字：宁可按未知处理，不能猜一个档位出来
        assertEquals(null, dolbyVisionProfileFromCodecString("dvhe"))
        assertEquals(null, dolbyVisionProfileFromCodecString("dvhe.ab.06"))
    }
}
