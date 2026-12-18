/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 播放信息 DTO：PlaybackInfo 请求和响应。
 *
 * 字段纪律：
 * - 请求体保留 UserId/IsPlayback/EnableDirectPlay/Stream/Transcoding/DeviceProfile/MediaSourceId/AudioStreamIndex/SubtitleStreamIndex
 * - 不包含 Renderer 本地状态（如 ownerItemId）
 * - DeviceProfile 是泛型 Map，由 S6 playback 层填充实际内容
 */

package com.vplay.android.data.emby.dto

import com.vplay.android.domain.model.DeviceProfile
import kotlinx.serialization.Serializable

@Serializable
data class PlaybackInfoRequestDto(
    val Id: String? = null,
    val UserId: String? = null,
    val MaxStreamingBitrate: Long? = null,
    val StartTimeTicks: Long? = null,
    val AudioStreamIndex: Int? = null,
    val SubtitleStreamIndex: Int? = null,
    val MaxAudioChannels: Int? = null,
    val MediaSourceId: String? = null,
    val LiveStreamId: String? = null,
    val DeviceProfile: DeviceProfileDto? = null,
    val EnableDirectPlay: Boolean? = null,
    val EnableDirectStream: Boolean? = null,
    val EnableTranscoding: Boolean? = null,
    val AllowInterlacedVideoStreamCopy: Boolean? = null,
    val AllowVideoStreamCopy: Boolean? = null,
    val AllowAudioStreamCopy: Boolean? = null,
    val IsPlayback: Boolean? = null,
    val AutoOpenLiveStream: Boolean? = null,
    val CurrentPlaySessionId: String? = null
)

@Serializable
data class PlaybackInfoResponseDto(
    val MediaSources: List<MediaSourceDto>? = null,
    val PlaySessionId: String? = null,
    val ErrorCode: String? = null
)

@Serializable
data class MediaSourceDto(
    val Id: String? = null,
    val Name: String? = null,
    val Path: String? = null,
    val DirectStreamUrl: String? = null,
    val AddApiKeyToDirectStreamUrl: Boolean? = null,
    val TranscodingUrl: String? = null,
    val RequiredHttpHeaders: Map<String, String>? = null,
    val IsRemote: Boolean? = null,
    val Container: String? = null,
    val Bitrate: Int? = null,
    val Size: Long? = null,
    val SupportsDirectPlay: Boolean? = null,
    val SupportsDirectStream: Boolean? = null,
    val MediaStreams: List<MediaStreamDto>? = null
)

@Serializable
data class MediaStreamDto(
    val Index: Int? = null,
    val Type: String? = null,
    val Codec: String? = null,
    val Language: String? = null,
    val DisplayTitle: String? = null,
    val IsDefault: Boolean? = null,
    val IsExternal: Boolean? = null,
    val IsTextSubtitleStream: Boolean? = null,
    val SupportsExternalStream: Boolean? = null,
    val Path: String? = null,
    val Width: Int? = null,
    val Height: Int? = null,
    val AverageFrameRate: Double? = null,
    val RealFrameRate: Double? = null,
    val BitRate: Int? = null,
    val Channels: Int? = null,
    val SampleRate: Int? = null,
    val ColorTransfer: String? = null,
    val ColorPrimaries: String? = null,
    val ColorSpace: String? = null,
    val VideoRange: String? = null,
    val BitDepth: Int? = null,
    val PixelFormat: String? = null,
    val AspectRatio: String? = null,
)

@Serializable
data class DeviceProfileDto(
    val Name: String? = null,
    val SupportedMediaTypes: String? = null,
    val MaxStreamingBitrate: Long? = null,
    val MaxStaticBitrate: Int? = null,
    val MusicStreamingTranscodingBitrate: Int? = null,
    val MaxStaticMusicBitrate: Int? = null,
    val DirectPlayProfiles: List<DirectPlayProfileDto>? = null,
    val SubtitleProfiles: List<SubtitleProfileDto>? = null,
    val ResponseProfiles: List<ResponseProfileDto>? = null,
    val TranscodingProfiles: List<TranscodingProfileDto>? = null,
    val ContainerProfiles: List<ContainerProfileDto>? = null,
    val CodecProfiles: List<CodecProfileDto>? = null
) : DeviceProfile

@Serializable
data class DirectPlayProfileDto(
    val Type: String? = null,
    val Container: String? = null,
    val VideoCodec: String? = null,
    val AudioCodec: String? = null
)

@Serializable
data class SubtitleProfileDto(
    val Format: String? = null,
    val Method: String? = null
)

@Serializable
data class ResponseProfileDto(
    val Type: String? = null,
    val Container: String? = null,
    val MimeType: String? = null
)

@Serializable
data class TranscodingProfileDto(
    val Type: String? = null,
    val Container: String? = null,
    val VideoCodec: String? = null,
    val AudioCodec: String? = null,
    val Protocol: String? = null,
    val MaxAudioChannels: String? = null,
    val MinSegments: Int? = null,
    val SegmentLength: Int? = null,
    val BreakOnNonKeyFrames: Boolean? = null,
    val AllowInterlacedVideoStreamCopy: Boolean? = null
)

@Serializable
data class ContainerProfileDto(
    val Type: String? = null,
    val Container: String? = null,
    val Conditions: List<ProfileConditionDto>? = null
)

@Serializable
data class CodecProfileDto(
    val Type: String? = null,
    val Codec: String? = null,
    val Container: String? = null,
    val Conditions: List<ProfileConditionDto>? = null,
    val ApplyConditions: List<ProfileConditionDto>? = null
)

@Serializable
data class ProfileConditionDto(
    val Condition: String? = null,
    val Property: String? = null,
    val Value: String? = null,
    val IsRequired: Boolean? = null
)
