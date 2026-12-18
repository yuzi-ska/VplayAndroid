package com.vplay.android.ui

import android.content.ComponentName
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.ExternalResource
import org.robolectric.Shadows

/**
 * release 变体不包含 `ui-test-manifest`，正式包清单不注册 `ComponentActivity`；
 * 在 Robolectric `ShadowPackageManager` 中按需补充宿主 Activity，使 `:app:testReleaseUnitTest`
 * 与 `:app:testDebugUnitTest` 均可运行 Compose UI 测试而不污染正式包清单。
 */
class ComposeRobolectricHostActivityRule : ExternalResource() {
    override fun before() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component = ComponentName(context.packageName, ComponentActivity::class.java.name)
        Shadows.shadowOf(context.packageManager).addActivityIfNotPresent(component)
    }
}
