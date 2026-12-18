package com.vplay.android.ui.player

import com.vplay.android.data.emby.dto.ThumbnailInfoDto
import com.vplay.android.data.emby.dto.ThumbnailSetDto
import com.vplay.android.data.repository.thumbnailSetToSeekThumbnails
import com.vplay.android.domain.model.SeekThumbnail
import com.vplay.android.domain.model.SeekThumbnails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 无 trickplay 索引时的降级契约：必须是可区分的「无索引」，而不是「空列表/还没加载」。 */
class SeekIndexStateTest {

    private fun dto(vararg items: ThumbnailInfoDto) = ThumbnailSetDto(items.toList())

    @Test
    fun missingOrEmptyIndex_mapsToUnavailable() {
        // 204/404
        assertNull(thumbnailSetToSeekThumbnails(null, "item", "src"))
        // 200 + {"Thumbnails":[]}：服务端明确没有索引
        assertNull(thumbnailSetToSeekThumbnails(dto(), "item", "src"))
        // 帧全被过滤掉（PositionTicks < 0 / 空 ImageTag）同样算无索引
        assertNull(
            thumbnailSetToSeekThumbnails(
                dto(ThumbnailInfoDto(PositionTicks = -1, ImageTag = "t"), ThumbnailInfoDto(ImageTag = "")),
                "item",
                "src",
            ),
        )
    }

    @Test
    fun indexWithFrames_keepsSortedFrames() {
        val result = thumbnailSetToSeekThumbnails(
            dto(
                ThumbnailInfoDto(PositionTicks = 200_000_000, ImageTag = "b"),
                ThumbnailInfoDto(PositionTicks = 100_000_000, ImageTag = "a"),
            ),
            "item",
            "src",
        )
        assertEquals(listOf(100_000_000L, 200_000_000L), result!!.frames.map { it.positionTicks })
        assertEquals("src", result.mediaSourceId)
    }

    @Test
    fun onlyReadyState_rendersThumbnails() {
        // 无索引 / 加载中 / 未加载 / 失败都不进入缩略图渲染分支 → 横滑只留秒数提示
        assertNull(seekIndexThumbnails(SeekIndexState.Unavailable))
        assertNull(seekIndexThumbnails(SeekIndexState.Loading))
        assertNull(seekIndexThumbnails(SeekIndexState.NotLoaded))
        assertNull(seekIndexThumbnails(SeekIndexState.Failed))
        assertNotNull(
            seekIndexThumbnails(
                SeekIndexState.Ready(SeekThumbnails("item", "src", listOf(SeekThumbnail(0, "tag")))),
            ),
        )
    }
}
