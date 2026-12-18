package com.vplay.android.ui.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.ui.ComposeRobolectricHostActivityRule
import com.vplay.android.ui.components.PlayableEpisodeRow
import com.vplay.android.ui.home.HomeResumeLead
import com.vplay.android.ui.theme.VplayTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetailInteractionTest {
    @get:Rule(order = 0)
    val host = ComposeRobolectricHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun seriesPlayed_requiresExplicitConfirmation() {
        var updates = 0
        compose.setContent {
            MaterialTheme {
                DetailActions(
                    item = BaseItem(id = "s", type = "Series", name = "示例剧集"),
                    playbackTarget = null,
                    canPlay = false,
                    accentColor = Color.Blue,
                    onPlayClick = {},
                    onFavoriteClick = {},
                    onPlayedClick = { updates++ },
                )
            }
        }
        compose.onNodeWithContentDescription("标记全剧已看").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertEquals(0, updates) }
        compose.onNodeWithContentDescription("标记全剧已看").performClick()
        compose.onNodeWithText("标记全剧已看").performClick()
        compose.runOnIdle { assertEquals(1, updates) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun currentEpisode_onlyThumbnailPlaysAndTitleDoesNotReopen() {
        val episode = BaseItem("ep", "本集标题", "Episode")
        var played = ""
        compose.setContent {
            MaterialTheme {
                SeasonEpisodesRow(
                    episodes = listOf(episode),
                    currentEpisodeId = episode.id,
                    serverUrl = "https://example.com",
                    apiKey = "",
                    accentColor = Color.Blue,
                    onEpisodeClick = { error("不应重复打开当前集") },
                    onPlayEpisode = { played = it.id },
                    showingEpisode = true,
                )
            }
        }
        compose.onNodeWithText("当前").assertDoesNotExist()
        compose.onNodeWithText(episode.name).assertHasNoClickAction()
        compose.onNode(hasContentDescription(episode.name) and hasClickAction()).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(episode.id, played) }
    }

    @Test
    fun lead_splitsPosterSeriesEpisodeAndPlayTargets() {
        val actions = mutableListOf<String>()
        val item = BaseItem("episode", "第一集", "Episode", seriesId = "series", seriesName = "示例剧集")
        compose.setContent {
            MaterialTheme {
                HomeResumeLead(
                    item = item,
                    session = EmbySession(serverUrl = "https://example.com", accessToken = "", userId = "test"),
                    onDetail = { actions += it },
                    onPlay = { actions += "play" },
                )
            }
        }
        val poster = compose.onNodeWithContentDescription("示例剧集").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("示例剧集", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val caption = compose.onNodeWithText("第一集", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(poster.top, title.top, 1f)
        assertEquals(poster.bottom, caption.bottom, 1f)
        compose.onNodeWithContentDescription("示例剧集").performClick()
        compose.onNodeWithText("示例剧集").performClick()
        compose.onNodeWithText("第一集").performClick()
        compose.onNodeWithContentDescription("第一集").performClick()
        compose.runOnIdle { assertEquals(listOf("series", "series", "episode", "play"), actions) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun phoneLead_balancesChineseSeriesTitleAndKeepsEpisodeLink() {
        val series = "月光下的山海之旅！"
        val item = BaseItem(
            "ep", "《山中的回声》", "Episode", seriesName = series, seriesId = "series",
            parentIndexNumber = 2, indexNumber = 6,
        )
        var opened = ""
        compose.setContent {
            MaterialTheme(typography = VplayTypography) {
                Box(Modifier.width(360.dp)) {
                    HomeResumeLead(
                        item, EmbySession(serverUrl = "https://example.com", accessToken = "", userId = "test"),
                        onDetail = { opened = it }, onPlay = {},
                    )
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(series, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(2, layout.lineCount)
        assertTrue("末行不应只剩一个字和标点", series.length - layout.getLineStart(1) >= 3)
        assertTrue(!layout.isLineEllipsized(1))
        compose.onNodeWithText("S2E6 · 《山中的回声》").performClick()
        compose.runOnIdle { assertEquals("ep", opened) }
    }

    @Test
    fun resultRow_imagePlaysAndTitleOpensDetails() {
        val actions = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                PlayableEpisodeRow(
                    BaseItem("episode", "第一集", "Episode"), "https://example.com", "",
                    onPlay = { actions += "play" },
                    onDetail = { actions += "detail" },
                )
            }
        }
        compose.onNodeWithContentDescription("第一集").performClick()
        compose.onNodeWithText("第一集").performClick()
        compose.runOnIdle { assertEquals(listOf("play", "detail"), actions) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun swipingAcrossEpisodes_doesNotStartPlayback() {
        val episodes = (1..10).map { BaseItem("ep$it", "第 $it 集", "Episode") }
        compose.setContent {
            MaterialTheme {
                SeasonEpisodesRow(
                    episodes, null, "https://example.com", "", Color.Blue,
                    onEpisodeClick = { error("滑动不应进入详情") },
                    onPlayEpisode = { error("滑动不应播放") },
                    showingEpisode = false,
                )
            }
        }
        compose.onNodeWithContentDescription("第 1 集").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("第 3 集").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun preview_splitTargetsKeepTheCurrentEpisodeAndPlayTheFilteredItem() {
        val actions = mutableListOf<String>()
        val first = BaseItem("first", "示例甲", "Episode", indexNumber = 1)
        val second = BaseItem("second", "示例乙", "Episode", indexNumber = 2)
        compose.setContent {
            MaterialTheme {
                EpisodeSeasonPreviewPage(
                    currentEpisode = first,
                    episodes = listOf(first, second, first.copy(id = "third", name = "其他", indexNumber = 3)),
                    parentSeriesName = "示例剧集",
                    serverUrl = "https://example.com",
                    apiKey = "",
                    accentColor = Color.Blue,
                    sortOrder = EpisodePreviewSortOrder.DESCENDING,
                    onSortOrderChange = {},
                    searchQuery = "示例",
                    onSearchQueryChange = {},
                    onEpisodeClick = { actions += it },
                    onPlayEpisode = { actions += "播放" + it.id },
                    onParentSeriesClick = null,
                    onDismiss = { actions += "返回" },
                )
            }
        }
        compose.onNodeWithContentDescription("其他").assertDoesNotExist()
        compose.onNodeWithContentDescription(second.name).performClick()
        compose.onNodeWithText(second.name, substring = true).performClick()
        compose.onNodeWithContentDescription(first.name).performClick()
        compose.onNodeWithText(first.name, substring = true).performClick()
        compose.runOnIdle { assertEquals(listOf("播放second", "second", "播放first", "返回"), actions) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cachedSeason_refreshDoesNotMoveVisibleEpisodes() {
        val request = mutableStateOf<SeasonRequest?>(null)
        val episode = BaseItem("episode", "第一集", "Episode", seasonId = "season")
        compose.setContent {
            MaterialTheme {
                DetailEpisodeSection(
                    item = BaseItem("series", "全集", "Series"),
                    seasons = listOf(BaseItem("season", "第一季", "Season")),
                    selectedSeasonId = "season",
                    request = request.value,
                    episodes = listOf(episode),
                    playbackTarget = episode,
                    serverUrl = "https://example.com",
                    apiKey = "",
                    accentColor = Color.Blue,
                    onSeasonClick = {},
                    onEpisodeClick = {},
                    onPlayEpisode = {},
                    onOpenPreview = {},
                )
            }
        }
        fun top() = compose.onNodeWithContentDescription(episode.name).fetchSemanticsNode().boundsInRoot.top
        val initial = top()
        compose.runOnIdle { request.value = SeasonRequest.Loading("season") }
        assertEquals(initial, top(), 0f)
        compose.runOnIdle { request.value = null }
        assertEquals(initial, top(), 0f)
    }

    @Test
    fun shortOverview_hasNoExpandAction() {
        compose.setContent { MaterialTheme { DetailOverview("一行简介", Color.Blue) } }
        compose.onNodeWithText("一行简介").assertIsDisplayed()
        compose.onNodeWithText("查看全部").assertDoesNotExist()
    }

    @Test
    fun longOverview_expandsAndCollapses() {
        compose.setContent { MaterialTheme { DetailOverview((1..6).joinToString("\n") { "第 $it 行" }, Color.Blue) } }
        compose.onNodeWithText("查看全部").performClick()
        compose.onNodeWithText("收起").performClick()
        compose.onNodeWithText("查看全部").assertIsDisplayed()
    }
}
