/*
 * 创建时间：2026-06-22 12:00:00
 *
 * DTO 序列化测试：验证 AppJson 配置与 DTO 序列化/反序列化行为。
 */

package com.vplay.android.emby

import com.vplay.android.core.serialization.AppJson
import com.vplay.android.data.emby.dto.AuthenticateByNameResultDto
import com.vplay.android.data.emby.dto.AuthenticateUserByNameDto
import com.vplay.android.data.emby.dto.BaseItemDto
import com.vplay.android.data.emby.dto.DeviceProfileDto
import com.vplay.android.data.emby.dto.ItemsResponseDto
import com.vplay.android.data.emby.dto.MediaSourceDto
import com.vplay.android.data.emby.dto.MediaStreamDto
import com.vplay.android.data.emby.dto.PlaybackInfoRequestDto
import com.vplay.android.data.emby.dto.PlaybackInfoResponseDto
import com.vplay.android.data.emby.dto.PlaybackProgressPayloadDto
import com.vplay.android.data.emby.dto.PlayMethodDto
import com.vplay.android.data.emby.dto.StudioDto
import com.vplay.android.data.emby.dto.TranscodingProfileDto
import com.vplay.android.data.emby.dto.ViewDto
import com.vplay.android.data.emby.toDomain
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DtoSerializationTest {

    @Test
    fun `PlaybackInfoResponseDto - deserialize full response`() {
        val json = """
            {
                "MediaSources": [
                    {
                        "Id": "source-1",
                        "Name": "Test Video",
                        "Path": "/path/to/video.mp4",
                        "Container": "mp4",
                        "Bitrate": 8000000,
                        "SupportsDirectPlay": true,
                        "SupportsDirectStream": true
                    }
                ],
                "PlaySessionId": "session-123"
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<PlaybackInfoResponseDto>(json)

        assertNotNull(result.MediaSources)
        assertEquals(1, result.MediaSources!!.size)
        assertEquals("source-1", result.MediaSources!![0].Id)
        assertEquals("Test Video", result.MediaSources!![0].Name)
        assertEquals("session-123", result.PlaySessionId)
        assertNull(result.ErrorCode)
    }

    @Test
    fun `PlaybackInfoResponseDto - deserialize with error code`() {
        val json = """
            {
                "MediaSources": null,
                "ErrorCode": "NoCompatibleStream"
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<PlaybackInfoResponseDto>(json)

        assertNull(result.MediaSources)
        assertEquals("NoCompatibleStream", result.ErrorCode)
    }

    @Test
    fun `PlaybackInfoResponseDto - ignores unknown fields`() {
        val json = """
            {
                "MediaSources": [],
                "PlaySessionId": "session-123",
                "UnknownField": "should-be-ignored",
                "AnotherUnknown": 123
            }
        """.trimIndent()

        // Should not throw exception
        val result = AppJson.decodeFromString<PlaybackInfoResponseDto>(json)

        assertEquals("session-123", result.PlaySessionId)
    }

    @Test
    fun `PlaybackInfoRequestDto - serialize official playback fields`() {
        val request = PlaybackInfoRequestDto(
            Id = "item-123",
            UserId = "user-123",
            MaxStreamingBitrate = 120_000_000L,
            StartTimeTicks = 0L,
            DeviceProfile = DeviceProfileDto(
                Name = "Vplay Android Media3",
                SupportedMediaTypes = "Audio,Video",
                MaxStreamingBitrate = 120_000_000L,
                TranscodingProfiles = listOf(
                    TranscodingProfileDto(
                        Type = "Video",
                        Container = "ts",
                        Protocol = "hls"
                    )
                )
            ),
            IsPlayback = true,
            AutoOpenLiveStream = true
        )

        val json = AppJson.encodeToString(request)

        // DeviceProfile 序列化为单个对象，Emby 服务端期望设备能力对象而非数组
        assertTrue(json.contains("\"DeviceProfile\":{"))
        assertTrue(json.contains("\"MaxStreamingBitrate\":120000000"))
        assertTrue(json.contains("\"StartTimeTicks\":0"))
        assertTrue(json.contains("\"SupportedMediaTypes\":\"Audio,Video\""))
        assertTrue(json.contains("\"Protocol\":\"hls\""))
    }

    @Test
    fun `MediaSourceDto - deserialize with media streams`() {
        val json = """
            {
                "Id": "source-1",
                "MediaStreams": [
                    {
                        "Index": 0,
                        "Type": "Video",
                        "Codec": "h264",
                        "Width": 1920,
                        "Height": 1080
                    },
                    {
                        "Index": 1,
                        "Type": "Audio",
                        "Codec": "aac",
                        "Channels": 2
                    }
                ]
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<MediaSourceDto>(json)

        assertNotNull(result.MediaStreams)
        assertEquals(2, result.MediaStreams!!.size)
        assertEquals(0, result.MediaStreams!![0].Index)
        assertEquals("Video", result.MediaStreams!![0].Type)
        assertEquals(1, result.MediaStreams!![1].Index)
        assertEquals("Audio", result.MediaStreams!![1].Type)
    }

    @Test
    fun `MediaSourceDto - does not route standalone attachments into media streams`() {
        val json = """
            {
                "Id": "source-1",
                "MediaAttachments": [
                    {
                        "Index": 8,
                        "Codec": "otf",
                        "FileName": "subset-b.otf",
                        "AttachmentSize": 8192,
                        "MimeType": "font/otf",
                        "DeliveryUrl": "/Videos/font/8"
                    }
                ]
            }
        """.trimIndent()

        val domain = AppJson.decodeFromString<MediaSourceDto>(json).toDomain()

        assertTrue(domain.mediaStreams.isEmpty())
    }

    @Test
    fun `MediaStreamDto - deserialize full fields`() {
        val json = """
            {
                "Index": 0,
                "Type": "Subtitle",
                "Codec": "srt",
                "Language": "eng",
                "DisplayTitle": "English",
                "IsDefault": true,
                "IsExternal": false,
                "IsTextSubtitleStream": true,
                "SupportsExternalStream": true
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<MediaStreamDto>(json)

        assertEquals(0, result.Index)
        assertEquals("Subtitle", result.Type)
        assertEquals("srt", result.Codec)
        assertEquals("eng", result.Language)
        assertEquals("English", result.DisplayTitle)
        assertTrue(result.IsDefault == true)
        assertTrue(result.IsExternal == false)
        assertTrue(result.IsTextSubtitleStream == true)
        assertTrue(result.SupportsExternalStream == true)
    }

    @Test
    fun `PlaybackProgressPayloadDto - serialize with PlayMethod enum`() {
        val payload = PlaybackProgressPayloadDto(
            ItemId = "item-123",
            PositionTicks = 10_000_000_000L,
            IsPaused = false,
            PlayMethod = PlayMethodDto.DirectPlay,
            QueueableMediaTypes = listOf("Video", "Audio")
        )

        val json = AppJson.encodeToString(payload)

        assertTrue(json.contains("DirectPlay"))
        assertTrue(json.contains("Video"))
        assertTrue(json.contains("Audio"))
    }

    @Test
    fun `PlaybackProgressPayloadDto - deserialize with PlayMethod enum`() {
        val json = """
            {
                "ItemId": "item-123",
                "PositionTicks": 10000000000,
                "PlayMethod": "Transcode"
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<PlaybackProgressPayloadDto>(json)

        assertEquals("item-123", result.ItemId)
        assertEquals(10_000_000_000L, result.PositionTicks)
        assertEquals(PlayMethodDto.Transcode, result.PlayMethod)
    }

    @Test
    fun `ItemsResponseDto - deserialize with BaseItemDto`() {
        val json = """
            {
                "Items": [
                    {
                        "Id": "item-1",
                        "Name": "Test Movie",
                        "Type": "Movie",
                        "ProductionYear": 2024,
                        "Overview": "Test overview"
                    },
                    {
                        "Id": "item-2",
                        "Name": "Test Show",
                        "Type": "Series"
                    }
                ],
                "TotalRecordCount": 2
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<ItemsResponseDto<BaseItemDto>>(json)

        assertNotNull(result.Items)
        assertEquals(2, result.Items!!.size)
        assertEquals("item-1", result.Items!![0].Id)
        assertEquals("Test Movie", result.Items!![0].Name)
        assertEquals("item-2", result.Items!![1].Id)
        assertEquals("Test Show", result.Items!![1].Name)
        assertEquals(2, result.TotalRecordCount)
    }

    @Test
    fun `ItemsResponseDto - deserialize with ViewDto`() {
        val json = """
            {
                "Items": [
                    {
                        "Id": "view-1",
                        "Name": "Movies",
                        "CollectionType": "movies",
                        "ImageTags": {
                            "Primary": "primary-tag"
                        },
                        "BackdropImageTags": ["backdrop-tag"],
                        "PrimaryImageTag": "primary-tag"
                    },
                    {
                        "Id": "view-2",
                        "Name": "TV Shows",
                        "CollectionType": "tvshows"
                    }
                ],
                "TotalRecordCount": 2
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<ItemsResponseDto<ViewDto>>(json)

        assertNotNull(result.Items)
        assertEquals(2, result.Items!!.size)
        assertEquals("view-1", result.Items!![0].Id)
        assertEquals("Movies", result.Items!![0].Name)
        assertEquals("movies", result.Items!![0].CollectionType)
        assertEquals("primary-tag", result.Items!![0].ImageTags!!["Primary"])
        assertEquals(listOf("backdrop-tag"), result.Items!![0].BackdropImageTags)
        assertEquals("primary-tag", result.Items!![0].PrimaryImageTag)

        val domain = result.Items!![0].toDomain()
        assertEquals("primary-tag", domain.imageTags["Primary"])
        assertEquals(listOf("backdrop-tag"), domain.backdropImageTags)
        assertEquals("primary-tag", domain.primaryImageTag)
    }

    @Test
    fun `AuthenticateByNameResultDto - deserialize success response`() {
        val json = """
            {
                "AccessToken": "access-token-123",
                "User": {
                    "Id": "user-456",
                    "Name": "Test User"
                }
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<AuthenticateByNameResultDto>(json)

        assertEquals("access-token-123", result.AccessToken)
        assertNotNull(result.User)
        assertEquals("user-456", result.User!!.Id)
        assertEquals("Test User", result.User!!.Name)
    }

    @Test
    fun `AuthenticateUserByNameDto - serialize login request`() {
        val request = AuthenticateUserByNameDto(
            Username = "testuser",
            Pw = "testpass"
        )

        val json = AppJson.encodeToString(request)

        assertTrue(json.contains("testuser"))
        assertTrue(json.contains("testpass"))
    }

    @Test
    fun `explicitNulls false - null fields not in output`() {
        val response = PlaybackInfoResponseDto(
            MediaSources = null,
            PlaySessionId = null,
            ErrorCode = null
        )

        val json = AppJson.encodeToString(response)

        // Should be empty object or just {}
        assertTrue(json == "{}" || json.trim() == "{}")
    }

    @Test
    fun `BaseItemDto - deserialize with ImageTags`() {
        val json = """
            {
                "Id": "item-1",
                "Name": "Test",
                "ImageTags": {
                    "Primary": "primary-tag",
                    "Thumb": "thumb-tag"
                },
                "BackdropImageTags": ["backdrop-1", "backdrop-2"]
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<BaseItemDto>(json)

        assertNotNull(result.ImageTags)
        assertEquals("primary-tag", result.ImageTags!!["Primary"])
        assertEquals("thumb-tag", result.ImageTags!!["Thumb"])
        assertNotNull(result.BackdropImageTags)
        assertEquals(2, result.BackdropImageTags!!.size)
    }

    @Test
    fun `BaseItemDto - deserialize PrimaryImageAspectRatio`() {
        // 官方 Fields=PrimaryImageAspectRatio 返回宽/高比值，用于客户端海报宽高比
        val json = """{"Id": "item-1", "Name": "Test", "PrimaryImageAspectRatio": 0.6667}"""

        val result = AppJson.decodeFromString<BaseItemDto>(json)

        assertEquals(0.6667, result.PrimaryImageAspectRatio!!, 0.0001)
    }

    @Test
    fun `StudioDto - deserialize NameLongIdPair with numeric Id`() {
        val json = """{"Name": "Syncopy", "Id": 1293}"""

        val result = AppJson.decodeFromString<StudioDto>(json)

        assertEquals("Syncopy", result.Name)
    }

    @Test
    fun `StudioDto - deserialize with null fields`() {
        val json = "{}"

        val result = AppJson.decodeFromString<StudioDto>(json)

        assertNull(result.Name)
    }

    @Test
    fun `BaseItemDto - deserialize with Studios object array`() {
        val json = """
            {
                "Id": "item-1",
                "Name": "Inception",
                "Studios": [
                    {"Name": "Syncopy", "Id": 1293},
                    {"Name": "Warner Bros.", "Id": 456}
                ]
            }
        """.trimIndent()

        val result = AppJson.decodeFromString<BaseItemDto>(json)

        val studios = result.Studios.orEmpty()
        assertEquals(2, studios.size)
        assertEquals("Syncopy", studios[0].Name)
        assertEquals("Warner Bros.", studios[1].Name)

        val domain = result.toDomain()
        assertEquals(listOf("Syncopy", "Warner Bros."), domain.studios)
    }
}
