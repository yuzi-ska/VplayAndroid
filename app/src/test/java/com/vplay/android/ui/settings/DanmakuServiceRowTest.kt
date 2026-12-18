package com.vplay.android.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.vplay.android.data.settings.DanmakuService
import com.vplay.android.ui.ComposeRobolectricHostActivityRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h720dp")
class DanmakuServiceRowTest {
    @get:Rule(order = 0)
    val host = ComposeRobolectricHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun dandanApiSummaryHidesUserTokenAndIndicatesPlainHttp() {
        val api = mutableStateOf(DanmakuService())
        compose.setContent {
            MaterialTheme {
                DanmakuServiceRow(api.value, saving = false, onSave = {})
            }
        }
        compose.onNodeWithText("Dandan API").assertIsDisplayed()
        compose.onNodeWithText("未配置").assertIsDisplayed()
        compose.onNodeWithText("添加").assertIsDisplayed()

        compose.runOnIdle { api.value = DanmakuService("https://example.com/proxy", "user-token") }
        compose.onNodeWithText("example.com").assertIsDisplayed()
        compose.onNodeWithText("user-token", substring = true).assertDoesNotExist()
        compose.onNodeWithText("更改").assertIsDisplayed()

        compose.runOnIdle { api.value = DanmakuService("http://example.com/user-token", legacy = true) }
        compose.onNodeWithText("example.com（明文）").assertIsDisplayed()
        compose.onNodeWithText("user-token", substring = true).assertDoesNotExist()
    }
}
