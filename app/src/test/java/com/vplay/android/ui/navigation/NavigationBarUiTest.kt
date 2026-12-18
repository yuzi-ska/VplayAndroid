package com.vplay.android.ui.navigation

import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.vplay.android.ui.ComposeRobolectricHostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavigationBarUiTest {

    @get:Rule(order = 0)
    val hostActivityRule = ComposeRobolectricHostActivityRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun sideNavRail_rendersAllTopTabsAndDispatchesRoutes() {
        val selectedRoutes = mutableListOf<String>()
        composeRule.setContent {
            MaterialTheme {
                SideNavRail(
                    currentRoute = Routes.HOME,
                    onTabSelect = { selectedRoutes += it },
                )
            }
        }

        composeRule.onNodeWithText("首页").assertIsDisplayed()
        composeRule.onNodeWithText("媒体库").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("收藏").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("设置").assertIsDisplayed().performClick()

        assertEquals(listOf(Routes.LIBRARY, Routes.FAVORITES, Routes.SETTINGS), selectedRoutes)
    }

    @Test
    fun bottomNavBar_systemInsetsAddSpaceWithoutShrinkingTabs() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            MaterialTheme {
                BottomNavBar(Routes.HOME, onTabSelect = {}, modifier = Modifier.testTag("bar"))
            }
        }
        fun bottomInset(px: Int) = composeRule.runOnIdle {
            val bars = WindowInsetsCompat.Type.navigationBars()
            ViewCompat.dispatchApplyWindowInsets(
                view,
                WindowInsetsCompat.Builder()
                    .setInsets(bars, Insets.of(0, 0, 0, px))
                    .setVisible(bars, true)
                    .build(),
            )
        }

        val bar = composeRule.onNodeWithTag("bar")
        val home = composeRule.onNodeWithText("首页")
        bottomInset(0)
        val barHeight = bar.fetchSemanticsNode().boundsInRoot.height
        val tabHeight = home.fetchSemanticsNode().boundsInRoot.height
        bottomInset(48)
        assertEquals(barHeight + 48f, bar.fetchSemanticsNode().boundsInRoot.height, 1f)
        assertEquals(tabHeight, home.fetchSemanticsNode().boundsInRoot.height, 1f)
    }

    @Test
    fun bottomNavBar_rendersAllTopTabsAndDispatchesRoutes() {
        val selectedRoutes = mutableListOf<String>()
        composeRule.setContent {
            MaterialTheme {
                BottomNavBar(
                    currentRoute = Routes.HOME,
                    onTabSelect = { selectedRoutes += it },
                )
            }
        }

        composeRule.onNodeWithText("首页").assertIsDisplayed()
        composeRule.onNodeWithText("媒体库").performClick()
        composeRule.onNodeWithText("设置").performClick()

        assertEquals(listOf(Routes.LIBRARY, Routes.SETTINGS), selectedRoutes)
    }
}
