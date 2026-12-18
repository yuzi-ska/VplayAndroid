package com.vplay.android.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.domain.repository.AppRelease
import com.vplay.android.domain.repository.ReleaseApk
import com.vplay.android.domain.repository.UpdateVerificationException
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import com.vplay.android.ui.ComposeRobolectricHostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp")
class ReleaseDialogTest {
    @get:Rule(order = 0)
    val host = ComposeRobolectricHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun downloadRequiresConfirmationAndOffersRetryOrCancel() {
        var downloads = 0
        val release = AppRelease("v1.1.0", "新版说明", "", ReleaseApk("vplay.apk", 1024, "0".repeat(64)))
        val transfer = CompletableDeferred<File>()
        val repo = FakeReleaseRepository(transfer = { _, progress ->
            downloads++
            if (downloads == 1) throw UpdateVerificationException()
            progress(45)
            transfer.await()
        }) { release }
        val updates = ReleaseUpdateViewModel(repo, NoOpSettingsStore, "1.0.0")
        compose.setContent {
            UpdateButton(updates)
            ReleaseDialog(updates)
        }
        compose.onNodeWithText("检查更新").performClick()
        compose.onNodeWithText("立即更新").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, downloads) }
        compose.onNodeWithText("立即更新").performClick()
        compose.onNodeWithText("安装包校验失败，请重新下载。").assertIsDisplayed()
        compose.onNodeWithText("重新下载").performClick()
        compose.onNodeWithText("正在下载 45%").assertIsDisplayed()
        compose.onNodeWithText("取消下载").performClick()
        compose.runOnIdle {
            transfer.complete(File("cancelled.apk"))
            assertEquals(2, downloads)
            assertEquals(null, updates.available)
            assertEquals(UpdateStep.Offer, updates.step)
        }
    }

    @Test
    fun onlyExplicitDownloadOpensTheReleasePage() {
        var opened: String? = null
        val handler = object : UriHandler {
            override fun openUri(uri: String) { opened = uri }
        }
        val release = AppRelease("v1.1.0", "新版说明", "https://example.com/releases/tag/v1.1.0")
        val updates = ReleaseUpdateViewModel(FakeReleaseRepository { release }, NoOpSettingsStore, "1.0.0")
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) {
                UpdateButton(updates)
                ReleaseDialog(updates)
            }
        }
        compose.onNodeWithText("检查更新").performClick()
        compose.onNodeWithText("新版说明").assertIsDisplayed()
        compose.onNodeWithText("稍后").performClick()
        compose.runOnIdle { assertEquals(null, opened) }
        compose.onNodeWithText("检查更新").performClick()
        compose.onNodeWithText("前往 GitHub 下载").performClick()
        compose.runOnIdle { assertEquals(release.pageUrl, opened) }
    }
}
