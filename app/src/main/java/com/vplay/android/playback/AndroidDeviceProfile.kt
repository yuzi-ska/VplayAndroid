/*
 * 创建时间：2026-06-22 12:00:00
 *
 * Android DeviceProfile：Media3/MediaCodec 专用设备能力描述。
 *
 * 为什么不复用桌面 profile：
 * - 桌面 NATIVE_DEVICE_PROFILE 基于 mpv 宽解码能力
 * - Android Media3/MediaCodec 原生支持范围更窄，盲目复用桌面 profile 会导致 DirectPlay 命中但实际无法播放
 * - 产品禁止转码：不向服务端声明 TranscodingProfiles，播放只走 DirectPlay/DirectStream
 */

package com.vplay.android.playback

import com.vplay.android.data.emby.dto.DeviceProfileDto
import com.vplay.android.data.emby.dto.DirectPlayProfileDto
import com.vplay.android.data.emby.dto.SubtitleProfileDto
import com.vplay.android.data.emby.dto.ResponseProfileDto

/**
 * Android Media3 设备能力单例入口。
 */
object AndroidDeviceProfile {
    // 自构建 FFmpeg 扩展只打包 arm64-v8a 的 libffmpegJNI.so，加载失败（非 arm64）即无 DTS/TrueHD 解码器。
    private val ffmpegAudioAvailable: Boolean by lazy {
        try { System.loadLibrary("ffmpegJNI"); true } catch (_: UnsatisfiedLinkError) { false }
    }

    /**
     * 构建并返回 DeviceProfileDto 实例。
     */
    val deviceProfile: DeviceProfileDto by lazy { buildDeviceProfile(ffmpegAudioAvailable) }

    /**
     * 按实际软解能力声明 codec：产品禁转码，服务端判了 DirectPlay 就不回退，声明解不了的 codec 只会静音。
     */
    internal fun buildDeviceProfile(ffmpegAudioAvailable: Boolean): DeviceProfileDto =
        DeviceProfileDto(
            Name = "Vplay Android Media3",
            SupportedMediaTypes = "Audio,Video",
            MaxStreamingBitrate = 120_000_000L,
            MaxStaticBitrate = 120_000_000,
            MusicStreamingTranscodingBitrate = 384_000,
            MaxStaticMusicBitrate = 384_000,
            DirectPlayProfiles = listOf(
                // 视频 DirectPlay 配置
                DirectPlayProfileDto(
                    Type = "Video",
                    // 容器：mp4/mkv/webm/ts（去掉 avi/wmv/asf/mpg 等冷门，Media3 原生支持集中）
                    Container = "mp4,m4v,mov,mkv,webm,ts,mpegts",
                    // 视频编码：h264/hevc/av1/vp9（去掉 mpeg2/mpeg4/vc1/theora，MediaCodec 支持度有限）
                    VideoCodec = "h264,hevc,av1,vp9",
                    // 音频编码：aac/mp3/opus/vorbis/flac/ac3/eac3 走平台解码；dts/truehd 只有 arm64 软解能解
                    AudioCodec = "aac,mp3,opus,vorbis,flac,ac3,eac3" +
                        if (ffmpegAudioAvailable) ",dts,truehd" else ""
                ),
                // 音频 DirectPlay 配置
                DirectPlayProfileDto(
                    Type = "Audio",
                    Container = "mp3,aac,m4a,flac,ogg,opus,wav"
                )
            ),
            SubtitleProfiles = listOf(
                // External 优先，减少容器内封装解析复杂度
                SubtitleProfileDto(Format = "vtt", Method = "External"),
                SubtitleProfileDto(Format = "srt", Method = "External"),
                SubtitleProfileDto(Format = "ass", Method = "External"),
                SubtitleProfileDto(Format = "ssa", Method = "External"),
                // Embed 次之：Media3 直接解析内封 ASS/SSA；产品禁转码，不做服务端字幕转换
                SubtitleProfileDto(Format = "vtt", Method = "Embed"),
                SubtitleProfileDto(Format = "srt", Method = "Embed"),
                SubtitleProfileDto(Format = "ass", Method = "Embed"),
                SubtitleProfileDto(Format = "ssa", Method = "Embed")
                // 不声明 sub：Media3 没有 MicroDVD 文本解析器，也不依赖服务端转码
            ),
            ResponseProfiles = listOf(
                ResponseProfileDto(
                    Type = "Video",
                    Container = "mkv",
                    MimeType = "video/x-matroska"
                ),
                ResponseProfileDto(
                    Type = "Video",
                    Container = "mp4",
                    MimeType = "video/mp4"
                )
            ),
            // 产品禁止转码：不声明任何 TranscodingProfiles，避免服务端协商转码流
            TranscodingProfiles = emptyList(),
        )
}
