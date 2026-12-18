package com.vplay.android.ui.settings

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class UpdateInstallerTest {
    @Test
    fun installerGetsReadOnlyAccessOnlyInsideUpdateCache() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = installIntent(context, context.cacheDir.resolve("updates/update.apk"))
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("content", intent.data?.scheme)
        assertEquals("${context.packageName}.updates", intent.data?.authority)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertThrows(IllegalArgumentException::class.java) {
            installIntent(context, context.cacheDir.resolve("content_cache/private"))
        }
    }
}
