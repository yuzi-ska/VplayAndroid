package com.vplay.android.playback

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.OkHttpFactory
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlayMethod
import com.vplay.android.domain.model.PlaybackReport
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.SubtitleTrack
import com.vplay.android.test.FakeEmbyRepository
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.robolectric.RuntimeEnvironment
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackServiceCoordinatorBindingTest {
    private val first = EmbySession("https://example.com", "first-token", "user")
    private val header = EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN
    private val media = PlaybackSession(
        "film", playMethod = PlayMethod.DirectPlay, streamUrl = "https://example.com/film",
        httpHeaders = mapOf(header to first.accessToken),
    )
    private val reports = mutableListOf<Pair<String, EmbySession>>()
    private val listeners = mutableSetOf<Player.Listener>()
    private var cleared = 0
    private var stoppedPosition = 0L
    private val repository = object : FakeEmbyRepository() {
        override suspend fun reportPlaybackStarted(session: EmbySession, report: PlaybackReport) {
            reports += "start" to session
        }
        override suspend fun reportPlaybackProgress(session: EmbySession, report: PlaybackReport) {
            reports += "progress" to session
        }
        override suspend fun reportPlaybackStopped(session: EmbySession, report: PlaybackReport) {
            reports += "stop" to session
            stoppedPosition = report.positionTicks
        }
    }
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "getPlaybackState" -> Player.STATE_READY
            "isPlaying" -> true
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "getCurrentPosition" -> 1000L
            "getVolume" -> 1f
            "addListener" -> { listeners.add(args!![0] as Player.Listener); null }
            "removeListener" -> { listeners.remove(args!![0] as Player.Listener); null }
            "clearMediaItems" -> { cleared++; null }
            else -> null
        }
    } as Player

    @After fun reset() {
        PlaybackSessionRegistry.clear()
        ServerAddressRegistry.clear()
    }

    @Test
    fun mediaFirst_refreshKeepsBindingAndUsesNewCredentials() = runTest {
        val binding = PlaybackBinding(player, repository, this)
        PlaybackSessionRegistry.put("key", media, first)
        binding.onMediaChanged("key")
        assertTrue(listeners.isEmpty())
        binding.onAccountChanged(first)
        binding.onMediaChanged("key")
        advanceUntilIdle()
        val renewed = first.copy(accessToken = "next-token")
        binding.onAccountChanged(renewed)
        assertEquals(renewed.accessToken, PlaybackSessionRegistry.get("key")?.httpHeaders?.get(header))
        listeners.single().onPlaybackParametersChanged(PlaybackParameters(2f))
        advanceUntilIdle()
        PlaybackSessionRegistry.recordStopPosition("key", 42000L)
        binding.onMediaChanged(null)
        advanceUntilIdle()
        assertEquals(listOf("start" to first, "progress" to renewed, "stop" to renewed), reports)
        assertEquals(420_000_000L, stoppedPosition)
        assertFalse(PlaybackSessionRegistry.contains("key"))
        assertTrue(listeners.isEmpty())
        assertEquals(0, cleared)
    }

    @Test
    fun reopeningOriginalMediaAndSubtitle_usesLatestTokenAfterTwoRenewals() {
        MockWebServer().use { server ->
            val owner = first.copy(serverUrl = server.url("/").toString())
            val video = server.url("/video?api_key=first-token&signature=keep").toString()
            val subtitle = server.url("/subtitles?api_key=first-token").toString()
            PlaybackSessionRegistry.put("key", media.copy(
                streamUrl = video, externalSubtitles = listOf(SubtitleTrack(subtitle, 1, "srt")),
            ), owner)
            val factory = EmbyMediaSourceFactory.createDynamicDataSourceFactory(
                RuntimeEnvironment.getApplication(), OkHttpFactory.create(), "key",
            )
            for (token in listOf("second-token", "third-token")) {
                PlaybackSessionRegistry.forAccount("key", owner.copy(accessToken = token))
                val child = server.url("/child.m3u8?api_key=first-token&signature=keep")
                for (uri in listOf(Uri.parse(video), Uri.parse(child.toString()), SubtitleEncoding.encodeSubtitleUri(subtitle))) {
                    server.enqueue(MockResponse().setBody("sample"))
                    val source = factory.createDataSource()
                    try {
                        source.open(DataSpec(uri))
                    } finally {
                        source.close()
                    }
                    val request = server.takeRequest()
                    assertEquals(token, request.getHeader(header))
                    assertEquals(token, request.requestUrl!!.queryParameter("api_key"))
                    if (uri.scheme == "http") assertEquals("keep", request.requestUrl!!.queryParameter("signature"))
                }
            }
        }
    }

    @Test
    fun hlsChild_usesOnlyMappingsOfTheActiveServer() {
        val lan = "https://lan.example.com"
        ServerAddressRegistry.update(first.serverUrl, lan)
        PlaybackSessionRegistry.put("key", media.copy(streamUrl = "$lan/master.m3u8"), first)
        val segment = "${first.serverUrl}/segment.ts"
        assertEquals(first.accessToken, PlaybackSessionRegistry.request("key", segment).headers[header])
        ServerAddressRegistry.remove(first.serverUrl)
        ServerAddressRegistry.update("${first.serverUrl}/other", lan)
        assertEquals(first.accessToken, PlaybackSessionRegistry.request("key", segment).headers[header])
        assertTrue(PlaybackSessionRegistry.request("key", "$lan/segment.ts").headers.isEmpty())
        assertTrue(PlaybackSessionRegistry.request("key", "$lan/master.m3u8").headers.isEmpty())
        assertTrue(PlaybackSessionRegistry.request("key", "http://lan.example.com/clip.ts").headers.isEmpty())
    }

    @Test
    fun hlsChildren_renewOnlyAccountKeysAcrossMultiplePlaylists() {
        val master = "${first.serverUrl}/master.m3u8?api_key=first-token"
        PlaybackSessionRegistry.put("key", media.copy(streamUrl = master), first)
        PlaybackSessionRegistry.forAccount("key", first.copy(accessToken = "second-token"))
        PlaybackSessionRegistry.forAccount("key", first.copy(accessToken = "renewed"))
        for (old in listOf("first-token", "second-token")) {
            val child = "${first.serverUrl}/child.m3u8?api_key=$old"
            val request = PlaybackSessionRegistry.request("key", child)
            assertEquals("renewed", request.headers[header])
            assertEquals("${first.serverUrl}/child.m3u8?api_key=renewed", request.url)
        }
        val signed = "${first.serverUrl}/segment.ts?api_key=cdn&signature=keep"
        assertEquals(signed, PlaybackSessionRegistry.request("key", signed).url)
        val foreign = "https://cdn.example.com/clip.ts?signature=keep"
        val external = PlaybackSessionRegistry.request("key", "$foreign&api_key=first-token&api_key=cdn")
        assertTrue(external.headers.isEmpty())
        assertEquals("$foreign&api_key=cdn", external.url)
    }

    @Test
    fun foreignPlaylistSegment_keepsItsSignatureAndGetsNoAccountHeader() {
        PlaybackSessionRegistry.put("key", media, first)
        PlaybackSessionRegistry.forAccount("key", first.copy(accessToken = "renewed"))
        val foreign = "https://cdn.example.com/clip.ts?api_key=cdn"
        val request = PlaybackSessionRegistry.request("key", foreign)
        assertTrue(request.headers.isEmpty())
        assertEquals(foreign, request.url)
        assertEquals("renewed", PlaybackSessionRegistry.request("key", "https://example.com/clip.ts").headers[header])
    }

    @Test
    fun accountFirst_externalMediaNeverAcquiresCredentials() = runTest {
        val binding = PlaybackBinding(player, repository, this)
        binding.onAccountChanged(first)
        val external = media.copy(streamUrl = "https://other.example.com/movie?api_key=first-token", httpHeaders = emptyMap())
        PlaybackSessionRegistry.put("key", external, first)
        binding.onMediaChanged("key")
        advanceUntilIdle()
        binding.onAccountChanged(first.copy(accessToken = "new-token"))
        assertTrue(PlaybackSessionRegistry.get("key")!!.httpHeaders.isEmpty())
        assertEquals(external.streamUrl, PlaybackSessionRegistry.request("key", external.streamUrl).url)
        binding.onMediaChanged(null)
        advanceUntilIdle()
        assertEquals(listOf("start", "stop"), reports.map { it.first })
    }

    @Test
    fun differentAccountServerOrLogout_stopsOnlyOldMedia() = runTest {
        for (next in listOf(first.copy(userId = "other"), first.copy(serverUrl = "https://other.example.com"), null)) {
            val binding = PlaybackBinding(player, repository, this)
            binding.onAccountChanged(first)
            PlaybackSessionRegistry.put("key", media, first)
            binding.onMediaChanged("key")
            advanceUntilIdle()
            binding.onAccountChanged(next)
            binding.onMediaChanged(null)
            advanceUntilIdle()
            assertEquals(listOf("start" to first, "stop" to first), reports)
            assertFalse(PlaybackSessionRegistry.contains("key"))
            assertTrue(listeners.isEmpty())
            reports.clear()
        }
        assertEquals(3, cleared)
    }

    @Test
    fun navigationStop_hasFixedTargetsAndExcludesSameAccountRenewal() {
        PlaybackSessionRegistry.put("old", media, first)
        assertTrue(PlaybackSessionRegistry.mediaIdsToStop(first.copy(accessToken = "renewed")).isEmpty())
        val switched = first.copy(serverUrl = "https://other.example.com")
        val targets = PlaybackSessionRegistry.mediaIdsToStop(switched)
        PlaybackSessionRegistry.put("new", media, switched)
        assertEquals(setOf("old"), targets)
        assertEquals(setOf("old"), PlaybackSessionRegistry.mediaIdsToStop(switched))
        assertEquals(setOf("old", "new"), PlaybackSessionRegistry.mediaIdsToStop(null))
    }

    @Test
    fun oldMediaArrivingAfterAccountSwitch_cannotStartForNewUser() = runTest {
        val binding = PlaybackBinding(player, repository, this)
        PlaybackSessionRegistry.put("late", media, first)
        binding.onAccountChanged(first.copy(userId = "other"))
        binding.onMediaChanged("late")
        advanceUntilIdle()
        assertTrue(reports.isEmpty())
        assertEquals(1, cleared)
        assertFalse(PlaybackSessionRegistry.contains("late"))
    }

    @Test
    fun logoutBeforeMediaArrival_neverStartsLateMedia() = runTest {
        val binding = PlaybackBinding(player, repository, this)
        binding.onAccountChanged(first)
        binding.onAccountChanged(null)
        PlaybackSessionRegistry.put("late", media, first)
        binding.onMediaChanged("late")
        advanceUntilIdle()
        assertTrue(reports.isEmpty())
        assertFalse(PlaybackSessionRegistry.contains("late"))
        assertEquals(1, cleared)
    }

    @Test
    fun replacementAndReleaseBeforeAccountArrives_reclaimOnlyHandedOffItems() = runTest {
        val binding = PlaybackBinding(player, repository, this)
        for (key in listOf("old", "new", "pending")) PlaybackSessionRegistry.put(key, media, first)
        binding.onMediaChanged("old")
        binding.onMediaChanged("new")
        assertFalse(PlaybackSessionRegistry.contains("old"))
        assertTrue(PlaybackSessionRegistry.contains("new"))
        binding.onMediaChanged(null)
        assertFalse(PlaybackSessionRegistry.contains("new"))
        assertTrue(PlaybackSessionRegistry.contains("pending"))
    }

    @Test
    fun recordedStopPosition_isConsumedOnlyByTheReleasedMediaItem() {
        PlaybackSessionRegistry.clear()
        try {
            PlaybackSessionRegistry.recordStopPosition("episode-1|source-1", 42_000L)

            assertEquals(42_000L, PlaybackSessionRegistry.takeStopPosition("episode-1|source-1"))
            assertNull(PlaybackSessionRegistry.takeStopPosition("episode-1|source-1"))
        } finally {
            PlaybackSessionRegistry.clear()
        }
    }
}
