/*
 * 创建时间：2026-09-18 23:55:00
 *
 * 视频未生效时的诊断行与杜比视界阻断判定：release 包里 Logger.d 被 BuildConfig.DEBUG 关掉，而「视频轨没被选中」
 * 这类失败不会抛 PlaybackException，用户只看到有声无画，adb 侧也没有任何线索。
 *
 * 只回答两个问题：片源里 Media3 实际抽出了哪些视频轨（MIME + RFC 6381 codec 串，杜比视界的 profile 就编在
 * 串里），以及本机能不能解它、面板上报了哪些 HDR 类型。由 PlayerScreen 在每次轨道事件与首页直达播放的轨道
 * 快照上取一份解码器快照，同一份快照既出诊断行也出阻断判定。
 */

package com.vplay.android.playback

import android.app.Activity
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import com.vplay.android.core.log.Logger
import com.vplay.android.domain.playback.DolbyVisionBlock
import com.vplay.android.domain.playback.dolbyVisionProfileFromCodecString

private const val TAG = "VideoTrackDiagnostic"

/** 轨道条数上限（测试断言用同一份）：整行过长会被 logd 按单条上限截断，丢掉行尾的 displayHdrTypes。 */
internal const val DIAGNOSTIC_GROUP_LIMIT = 6

/**
 * 取当前显示：Activity 自己没有 getDisplay()，Context/ContextWrapper.getDisplay() 要 API 30，
 * 而 minSdk 是 26，所以 R 以上走 display、以下走 windowManager.defaultDisplay。
 */
internal fun playbackDisplayOf(activity: Activity?): Display? = when {
    activity == null -> null
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> activity.display
    else -> activity.windowManager.defaultDisplay
}

/**
 * 一次轨道事件只取一份「MIME → 支持它的解码器名」快照：构造 MediaCodecList 要向媒体服务取整机清单，
 * 不能每个 MIME 造一次；MediaCodecInfo.getSupportedTypes() 对非公开编解码器会抛，所以整份快照一次取一次兜。
 * 取不到返回 null——探针失败必须和「一个解码器都没有」区分开，否则会把查询失败说成「本机无对应解码器」。
 */
internal fun currentDecoderSnapshot(): Map<String, List<String>>? =
    try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .codecInfos
            .filterNot { it.isEncoder }
            .flatMap { info -> info.supportedTypes.map { type -> type.lowercase() to info.name } }
            .groupBy({ it.first }, { it.second })
    } catch (e: Exception) {
        Logger.w(TAG, "Decoder snapshot unavailable", e)
        null
    }

internal fun videoPathDiagnostic(
    tracks: Tracks,
    display: Display?,
    decoders: Map<String, List<String>>?,
): String {
    val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
    val groups = if (videoGroups.isEmpty()) {
        "no-video-track-group other=" +
            groupBriefs(tracks.groups.filter { it.type != C.TRACK_TYPE_VIDEO })
    } else {
        groupBriefs(videoGroups)
    }
    return "videoSelected=${videoGroups.any { it.isSelected }} tracks=[$groups] || " +
        "decoders=[${decoderBriefs(videoGroups, decoders)}] || displayHdrTypes=${hdrTypesBrief(display)}"
}

/**
 * 本机出不了画面的杜比视界片源 = 四条设备事实同时成立：当前没有任何视频轨被选中、片源里有
 * video/dolby-vision 轨、本机该 MIME 一个解码器都没有、Media3 自己就把这条轨判成不支持。
 * 四条都是 Media3 与系统给的实际结果，不按 profile 档位放行或拦截——档位与基础层能否独立显示没有
 * 一手依据，判严会拦掉本来能播的双层片源，判松就还是有声无画；档位只进 DolbyVisionBlock 供日志定位，
 * 见 domain/playback/DolbyVisionPlayback.kt。
 *
 * 第四条（[getTrackSupport]）是必需的，不是冗余：Media3 会把 video/dolby-vision 归到 HEVC 解码器上判能力，
 * 真机实测被拦的那条轨就是 `1=UNSUPPORTED_SUBTYPE`。只前三条时，控制器快照与 READY 瞬间
 * 「视频组尚未稳定选中」（PlayerScreen 的 READY 分支为此专门加了守卫）会被当成故障，
 * 把一集本来能播的片源判成不可播，而且这类错误不可恢复、READY 也抹不掉。
 *
 * 已经选中视频轨时绝不阻断：多视频轨片源可能选中的是另一条可播轨，未使用的 DV 轨不算故障。
 * 解码器快照为空引用或存在 DV 解码器时，跳过阻断判定。
 */
internal fun blockedDolbyVision(
    tracks: Tracks,
    decoders: Map<String, List<String>>?,
): DolbyVisionBlock? {
    if (tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) return null
    if (decoders == null) return null
    if (!decoderNames(decoders, MimeTypes.VIDEO_DOLBY_VISION).isNullOrEmpty()) return null

    val blocked = tracks.groups
        .filter { it.type == C.TRACK_TYPE_VIDEO }
        .asSequence()
        .flatMap { group -> (0 until group.length).map { group to it } }
        .firstOrNull { (group, index) ->
            group.getTrackFormat(index).sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION &&
                group.getTrackSupport(index) in unsupportedFormatSupports
        }
        ?: return null
    val format = blocked.first.getTrackFormat(blocked.second)

    return DolbyVisionBlock(
        mimeType = MimeTypes.VIDEO_DOLBY_VISION,
        codecs = format.codecs,
        profile = dolbyVisionProfileFromCodecString(format.codecs),
    )
}

/**
 * 只认「能力层面就不支持」这三档。EXCEEDS_CAPABILITIES 不在内：那是分辨率/码率超限，
 * 与非杜比视界片源共用同一条修法，不该由杜比视界判定顺带下结论。
 */
private val unsupportedFormatSupports = setOf(
    C.FORMAT_UNSUPPORTED_TYPE,
    C.FORMAT_UNSUPPORTED_SUBTYPE,
    C.FORMAT_UNSUPPORTED_DRM,
)

private fun groupBriefs(groups: List<Tracks.Group>): String {
    val shown = groups.take(DIAGNOSTIC_GROUP_LIMIT).joinToString(" | ") { group ->
        (0 until group.length).joinToString(", ") { index -> formatBrief(group.getTrackFormat(index), group, index) }
    }
    val omitted = groups.size - DIAGNOSTIC_GROUP_LIMIT
    return if (omitted > 0) "$shown | +$omitted groups omitted" else shown
}

/**
 * support 同时给布尔与带名字的枚举值：「压根不支持」和「超出能力/约束被放弃」是两种不同修法。
 * 必须打名字——`C.FORMAT_*` 在 Media3 1.10 是有序枚举（0=UNSUPPORTED_TYPE … 4=HANDLED），
 * 真机实测杜比视界轨是 1（UNSUPPORTED_SUBTYPE）而不是 0，光看数字会读错。
 */
private fun formatBrief(format: Format, group: Tracks.Group, index: Int): String =
    "${mimeBrief(format)}(codecs=${format.codecs ?: "-"}, ${format.width}x${format.height}, " +
        "supported=${group.isTrackSupported(index)}, support=${formatSupportName(group.getTrackSupport(index))}, " +
        "selected=${group.isTrackSelected(index)})"

private fun formatSupportName(@C.FormatSupport support: Int): String = when (support) {
    C.FORMAT_UNSUPPORTED_TYPE -> "0=UNSUPPORTED_TYPE"
    C.FORMAT_UNSUPPORTED_SUBTYPE -> "1=UNSUPPORTED_SUBTYPE"
    C.FORMAT_UNSUPPORTED_DRM -> "2=UNSUPPORTED_DRM"
    C.FORMAT_EXCEEDS_CAPABILITIES -> "3=EXCEEDS_CAPABILITIES"
    C.FORMAT_HANDLED -> "4=HANDLED"
    else -> "$support=UNKNOWN"
}

private fun mimeBrief(format: Format): String =
    format.sampleMimeType
        ?: if (format.containerMimeType != null) "unknown-in-${format.containerMimeType}" else "unknown"

/** 逐个 MIME 问一次快照；快照缺失要说明是探针失败，不能静默当成"没有解码器"。 */
private fun decoderBriefs(videoGroups: List<Tracks.Group>, decoders: Map<String, List<String>>?): String {
    if (decoders == null) return "snapshot-unavailable"
    val mimes = videoGroups
        .flatMap { group -> (0 until group.length).mapNotNull { group.getTrackFormat(it).sampleMimeType } }
        .distinct()
    if (mimes.isEmpty()) return "no-video-mime"
    return mimes.joinToString(" | ") { mime -> "$mime=[${decoderNames(decoders, mime)?.joinToString(",") ?: "none"}]" }
}

private fun decoderNames(snapshot: Map<String, List<String>>, mimeType: String): List<String>? =
    snapshot[mimeType.lowercase()]

/**
 * 诊断拼的是每次轨道事件都要走的一行，主线程上抛异常等于把播放器弄坏，所以能力读取整个包一层
 * runCatching：虚拟屏等非物理显示不保证能取到 HDR 能力，取不到就报 none，不影响播放。
 */
private fun hdrTypesBrief(display: Display?): String {
    if (display == null) return "no-display"
    val types = runCatching { display.hdrCapabilities?.supportedHdrTypes }.getOrNull()
    return if (types == null || types.isEmpty()) "none" else types.joinToString(",")
}
