package com.vplay.android.data.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.vplay.android.data.session.AesGcmTokenProtector
import com.vplay.android.data.session.PassthroughTokenProtector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServiceSettingsTest {
    @Test
    fun encryptedServiceReplacesLegacyUrlOnlyAfterSuccessfulSave() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val key = KeyGenerator.getInstance("AES").generateKey()
        val protector = AesGcmTokenProtector({ key })
        val store = DataStoreSettingsStore(context, protector)
        val oldKey = stringPreferencesKey("danmaku_base_url")
        val keyPair = stringPreferencesKey("danmaku_service")
        val oldAddress = "https://example.com/proxy/old-token/api/v2"
        context.settingsDataStore.edit { it[oldKey] = protector.protect(oldAddress) }
        val legacy = store.danmakuService()
        assertTrue(legacy.legacy)
        assertEquals(oldAddress, legacy.baseUrl)
        assertFalse(legacy.toString().contains("old-token"))

        val raw = DataStoreSettingsStore(context, PassthroughTokenProtector)
        val service = DanmakuService("https://example.com/proxy", "user-token")
        assertTrue(runCatching { raw.setDanmakuService(service) }.isFailure)
        assertEquals(legacy, store.danmakuService())
        store.setDanmakuService(service)
        val prefs = context.settingsDataStore.data.first()
        assertNull(prefs[oldKey])
        val encrypted = requireNotNull(prefs[keyPair])
        assertFalse(encrypted.contains(service.token))
        assertFalse(encrypted.contains(service.baseUrl))
        assertEquals(DanmakuService(), raw.danmakuService())
        val reopened = DataStoreSettingsStore(context, protector)
        assertEquals(service, reopened.danmakuService())
        assertEquals(service, reopened.settingsSnapshot().danmakuService)
        assertTrue(runCatching { raw.setDanmakuService(DanmakuService("https://example.com")) }.isFailure)
        assertEquals(service, reopened.danmakuService())
        assertEquals(service, reopened.settingsSnapshot().danmakuService)
        reopened.setDanmakuService(service.copy(token = ""))
        assertEquals(service.copy(token = ""), store.danmakuService())
        store.setDanmakuService(DanmakuService())
        assertEquals(DanmakuService(), reopened.danmakuService())
        assertNull(context.settingsDataStore.data.first()[keyPair])
    }

    @Test
    fun pageSnapshotsSharePreferencesAndRespectLegacySelection() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DataStoreSettingsStore(context, PassthroughTokenProtector)
        context.settingsDataStore.edit {
            it.clear()
            it[stringPreferencesKey("featured_source_view_id")] = "library-a"
        }
        store.setContinueWatchingViewIds(listOf("library-b"))
        store.setPreferredSubtitleLanguage("  zh  ")
        store.setAutoPlayNextEnabled(false)
        store.setMonetColorEnabled(false)
        store.setDisplayAspectMode(DisplayAspectMode.RATIO_16_9)
        store.setDanmakuPreferences(DanmakuPreferences(enabled = false))
        val snapshot = store.settingsSnapshot()
        assertEquals(listOf("library-a"), snapshot.sources.featuredViewIds)
        assertEquals(listOf("library-b"), snapshot.sources.continueWatchingViewIds)
        assertEquals(snapshot.sources, store.homeSources())
        assertEquals("zh", snapshot.playback.preferredSubtitleLanguage)
        assertEquals(DisplayAspectMode.RATIO_16_9, snapshot.playback.displayAspectMode)
        assertFalse(snapshot.playback.danmakuPreferences.enabled)
        assertFalse(snapshot.playback.autoPlayNextEnabled)
        assertFalse(snapshot.monetColorEnabled)
        assertEquals(snapshot.playback, store.playbackPreferences())
        store.setAutoPlayNextEnabled(true)
        assertTrue(store.autoPlayNextEnabled())
    }

    @Test
    fun automaticChecksRunAtMostOncePerDayAcrossInstances() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = DataStoreSettingsStore(context)
        val second = DataStoreSettingsStore(context)
        assertTrue(first.reserveAutomaticUpdateCheck(1000L))
        assertFalse(second.reserveAutomaticUpdateCheck(1000L))
        assertFalse(second.reserveAutomaticUpdateCheck(86_400_999L))
        assertTrue(second.reserveAutomaticUpdateCheck(86_401_000L))
        assertTrue(first.reserveAutomaticUpdateCheck(900L))
    }
}
