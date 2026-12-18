/*
 * 创建时间：2026-06-22 12:00:00
 *
 * AndroidDeviceProfile 测试：验证设备能力配置。
 */

package com.vplay.android.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidDeviceProfileTest {

    private fun videoAudioCodecs(ffmpegAudioAvailable: Boolean): List<String> =
        AndroidDeviceProfile.buildDeviceProfile(ffmpegAudioAvailable)
            .DirectPlayProfiles!!.first { it.Type == "Video" }.AudioCodec!!.split(",")

    @Test
    fun `deviceProfile - name is correct`() {
        val profile = AndroidDeviceProfile.deviceProfile
        assertEquals("Vplay Android Media3", profile.Name)
    }

    @Test
    fun `deviceProfile - bitrate limits are set`() {
        val profile = AndroidDeviceProfile.deviceProfile
        assertEquals(120_000_000L, profile.MaxStreamingBitrate)
        assertEquals(120_000_000, profile.MaxStaticBitrate)
        assertEquals(384_000, profile.MusicStreamingTranscodingBitrate)
    }

    @Test
    fun `deviceProfile - has DirectPlayProfiles`() {
        val profile = AndroidDeviceProfile.deviceProfile
        assertNotNull(profile.DirectPlayProfiles)
        assertEquals(2, profile.DirectPlayProfiles!!.size)
    }

    @Test
    fun `deviceProfile - video DirectPlayProfile has correct containers`() {
        val profile = AndroidDeviceProfile.deviceProfile
        val videoProfile = profile.DirectPlayProfiles!!.first { it.Type == "Video" }

        assertNotNull(videoProfile.Container)
        val containers = videoProfile.Container!!.split(",")
        assertTrue(containers.contains("mp4"))
        assertTrue(containers.contains("mkv"))
        assertTrue(containers.contains("webm"))
        assertTrue(containers.contains("ts"))
    }

    @Test
    fun `deviceProfile - video DirectPlayProfile has correct video codecs`() {
        val profile = AndroidDeviceProfile.deviceProfile
        val videoProfile = profile.DirectPlayProfiles!!.first { it.Type == "Video" }

        assertNotNull(videoProfile.VideoCodec)
        val codecs = videoProfile.VideoCodec!!.split(",")
        assertTrue(codecs.contains("h264"))
        assertTrue(codecs.contains("hevc"))
        assertTrue(codecs.contains("av1"))
        assertTrue(codecs.contains("vp9"))
    }

    @Test
    fun `deviceProfile - video DirectPlayProfile has correct audio codecs`() {
        val profile = AndroidDeviceProfile.deviceProfile
        val videoProfile = profile.DirectPlayProfiles!!.first { it.Type == "Video" }

        assertNotNull(videoProfile.AudioCodec)
        val codecs = videoProfile.AudioCodec!!.split(",")
        assertTrue(codecs.contains("aac"))
        assertTrue(codecs.contains("mp3"))
        assertTrue(codecs.contains("opus"))
        assertTrue(codecs.contains("vorbis"))
        assertTrue(codecs.contains("flac"))
        assertTrue(codecs.contains("ac3"))
        assertTrue(codecs.contains("eac3"))
    }

    @Test
    fun `deviceProfile - dts and truehd are declared only when FFmpeg audio decoding is available`() {
        val withFfmpeg = videoAudioCodecs(ffmpegAudioAvailable = true)
        assertTrue(withFfmpeg.contains("dts"))
        assertTrue(withFfmpeg.contains("truehd"))

        // 非 arm64 设备没有 libffmpegJNI.so：声明它就是判 DirectPlay 后静音
        val withoutFfmpeg = videoAudioCodecs(ffmpegAudioAvailable = false)
        assertFalse(withoutFfmpeg.contains("dts"))
        assertFalse(withoutFfmpeg.contains("truehd"))
    }

    @Test
    fun `deviceProfile - platform-decodable audio codecs are declared in both branches`() {
        listOf(true, false).forEach { ffmpegAudioAvailable ->
            val codecs = videoAudioCodecs(ffmpegAudioAvailable)
            listOf("aac", "mp3", "opus", "vorbis", "flac", "ac3", "eac3").forEach { codec ->
                assertTrue("$codec missing (ffmpeg=$ffmpegAudioAvailable)", codecs.contains(codec))
            }
        }
    }

    @Test
    fun `deviceProfile - never declares dts-hd which Emby reports as dts`() {
        listOf(true, false).forEach { ffmpegAudioAvailable ->
            assertFalse(videoAudioCodecs(ffmpegAudioAvailable).contains("dts-hd"))
        }
    }

    @Test
    fun `deviceProfile - has audio DirectPlayProfile`() {
        val profile = AndroidDeviceProfile.deviceProfile
        val audioProfile = profile.DirectPlayProfiles!!.first { it.Type == "Audio" }

        assertNotNull(audioProfile.Container)
        val containers = audioProfile.Container!!.split(",")
        assertTrue(containers.contains("mp3"))
        assertTrue(containers.contains("aac"))
        assertTrue(containers.contains("m4a"))
        assertTrue(containers.contains("flac"))
        assertTrue(containers.contains("ogg"))
        assertTrue(containers.contains("opus"))
        assertTrue(containers.contains("wav"))
    }

    @Test
    fun `deviceProfile - declares only subtitle formats Media3 renders directly`() {
        val subtitleProfiles = AndroidDeviceProfile.deviceProfile.SubtitleProfiles!!
        assertTrue(subtitleProfiles.isNotEmpty())
        // 不声明 sub 等无客户端解析器的格式：产品禁转码，声明了就只剩黑屏字幕
        assertTrue(subtitleProfiles.all {
            it.Format in setOf("vtt", "srt", "ass", "ssa") && it.Method in setOf("External", "Embed")
        })
    }

    @Test
    fun `deviceProfile - SubtitleProfiles includes vtt and srt as External`() {
        val profile = AndroidDeviceProfile.deviceProfile
        val subtitleProfiles = profile.SubtitleProfiles!!

        val vttExternal = subtitleProfiles.find { it.Format == "vtt" && it.Method == "External" }
        val srtExternal = subtitleProfiles.find { it.Format == "srt" && it.Method == "External" }
        val assExternal = subtitleProfiles.find { it.Format == "ass" && it.Method == "External" }

        assertNotNull(vttExternal)
        assertNotNull(srtExternal)
        assertNotNull(assExternal)
    }

    @Test
    fun `deviceProfile - SubtitleProfiles includes vtt and srt as Embed`() {
        val profile = AndroidDeviceProfile.deviceProfile
        val subtitleProfiles = profile.SubtitleProfiles!!

        val vttEmbed = subtitleProfiles.find { it.Format == "vtt" && it.Method == "Embed" }
        val srtEmbed = subtitleProfiles.find { it.Format == "srt" && it.Method == "Embed" }

        assertNotNull(vttEmbed)
        assertNotNull(srtEmbed)
    }

    @Test
    fun `deviceProfile - SubtitleProfiles includes ssa and embedded ass`() {
        val profile = AndroidDeviceProfile.deviceProfile
        val subtitleProfiles = profile.SubtitleProfiles!!

        assertNotNull(subtitleProfiles.find { it.Format == "ssa" && it.Method == "External" })
        assertNotNull(subtitleProfiles.find { it.Format == "ass" && it.Method == "Embed" })
        assertNotNull(subtitleProfiles.find { it.Format == "ssa" && it.Method == "Embed" })
    }

    @Test
    fun `deviceProfile - has ResponseProfiles`() {
        val profile = AndroidDeviceProfile.deviceProfile
        assertNotNull(profile.ResponseProfiles)
        assertEquals(2, profile.ResponseProfiles!!.size)
    }

    @Test
    fun `deviceProfile - ResponseProfiles includes mkv and mp4`() {
        val profile = AndroidDeviceProfile.deviceProfile
        val responseProfiles = profile.ResponseProfiles!!

        val mkvProfile = responseProfiles.find { it.Container == "mkv" }
        val mp4Profile = responseProfiles.find { it.Container == "mp4" }

        assertNotNull(mkvProfile)
        assertNotNull(mp4Profile)
        assertEquals("video/x-matroska", mkvProfile!!.MimeType)
        assertEquals("video/mp4", mp4Profile!!.MimeType)
    }

    @Test
    fun `deviceProfile - has no TranscodingProfiles`() {
        val profile = AndroidDeviceProfile.deviceProfile
        assertTrue(profile.TranscodingProfiles.isNullOrEmpty())
    }
}
