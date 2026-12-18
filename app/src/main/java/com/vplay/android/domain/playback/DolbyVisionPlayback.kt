/*
 * 创建时间：2026-09-19 00:20:00
 *
 * 杜比视界 codec 串的档位解析：只服务日志定位，不参与「这台设备能不能出画面」的判定。
 *
 * 为什么档位不再参与阻断判定：Media3 判视频轨支持度只看 sampleMimeType 在本机有没有解码器，
 * 它不看 profile；而「哪一档的基础层能脱离 RPU 重映射独立出正确画面」是杜比侧约定，查不到可引用的
 * 一手档位表（官方 supported-formats 只讲 DV in MP4 的解封装与 profile 级解码器选择）。按档位放行或
 * 拦截都是在替设备做猜测：判严了会把本来能播的双层片源拦成整屏报错，判松了继续是有声无画。
 * 真实设备事实是「这一刻有没有视频轨被选中」，阻断条件收敛在 `playback/VideoTrackDiagnostic.kt`。
 *
 * codec 串形如 dvhe.05.06 / dvh1.08.06（RFC 6381，由 Media3 的 Dolby Vision codec string 生成），
 * 第二段就是 profile。解析不出来按 null 处理，不猜档位。
 */

package com.vplay.android.domain.playback

/**
 * 本机出不了画面的杜比视界片源：记录「缺的是哪一部分」与片源自身档位，不承诺任何档位可回退。
 *
 * @param mimeType 需要但本机没有的解码组件对应的轨道 MIME（杜比视界轨固定是 video/dolby-vision）
 * @param codecs 片源自身的 RFC 6381 codec 串（如 dvhe.05.06），容器没写时为 null
 * @param profile 从 [codecs] 解析出的杜比视界 profile，解析不出来为 null
 */
data class DolbyVisionBlock(
    val mimeType: String,
    val codecs: String?,
    val profile: Int?,
)

/** 杜比视界 profile 号；非 DV 串或解析不出来返回 null。 */
fun dolbyVisionProfileFromCodecString(codecs: String?): Int? {
    val brand = codecs?.trim()?.lowercase() ?: return null
    val parts = brand.split('.')
    if (parts.firstOrNull() != "dvhe" && parts.firstOrNull() != "dvh1") return null
    return parts.getOrNull(1)?.toIntOrNull()
}
