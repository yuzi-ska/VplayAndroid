/*
 * 创建时间：2026-07-26 23:00:00
 *
 * 内网地址解析器测试：探测成功建立映射、同源/无地址/Id 不符/探测异常回退配置地址。
 */

package com.vplay.android.data.emby

import com.vplay.android.BuildConfig
import com.vplay.android.core.network.EmbyAuth
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.data.emby.dto.AuthenticateByNameResultDto
import com.vplay.android.data.emby.dto.AuthenticateUserByNameDto
import com.vplay.android.data.emby.dto.BaseItemDto
import com.vplay.android.data.emby.dto.EmbyItemUserDataDto
import com.vplay.android.data.emby.dto.ItemsResponseDto
import com.vplay.android.data.emby.dto.PersonDto
import com.vplay.android.data.emby.dto.PlaybackInfoRequestDto
import com.vplay.android.data.emby.dto.PlaybackInfoResponseDto
import com.vplay.android.data.emby.dto.PlaybackProgressPayloadDto
import com.vplay.android.data.emby.dto.PublicSystemInfoDto
import com.vplay.android.data.emby.dto.SystemInfoDto
import com.vplay.android.data.emby.dto.ViewDto
import com.vplay.android.data.repository.EmbyRepositoryImpl
import com.vplay.android.domain.model.EmbySession
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ServerAddressResolverTest {

    private val session = EmbySession(
        serverUrl = "https://public.example.com",
        accessToken = "token",
        userId = "u1",
    )
    private val httpSession = session.copy(serverUrl = "http://public.example.com:8096")

    @Before
    fun setUp() {
        ServerAddressRegistry.clear()
    }

    @After
    fun tearDown() {
        ServerAddressRegistry.clear()
    }

    private open class FakeSystemInfoApi(
        protected val systemInfo: SystemInfoDto? = null,
        protected val probeResult: PublicSystemInfoDto? = null,
    ) : EmbyApi {
        override suspend fun getThumbnailSet(auth: EmbyAuth, itemId: String, mediaSourceId: String?) =
            com.vplay.android.data.emby.dto.ThumbnailSetDto()
        var probedBaseUrl: String? = null
            private set

        override suspend fun getSystemInfo(auth: EmbyAuth): SystemInfoDto =
            systemInfo ?: throw IOException("system info unavailable")

        override suspend fun probePublicSystemInfo(baseUrl: String): PublicSystemInfoDto {
            probedBaseUrl = baseUrl
            return probeResult ?: throw IOException("probe unreachable")
        }

        private fun unsupported(): Nothing = throw UnsupportedOperationException("not used in resolver test")

        override suspend fun authenticateByName(
            serverUrl: String,
            authorizationHeader: String,
            payload: AuthenticateUserByNameDto,
        ): AuthenticateByNameResultDto = unsupported()

        override suspend fun getUserViews(auth: EmbyAuth, userId: String): ItemsResponseDto<ViewDto> = unsupported()

        override suspend fun getLatestItems(auth: EmbyAuth, userId: String, query: Map<String, Any?>): ItemsResponseDto<BaseItemDto> = unsupported()

        override suspend fun getResumeItems(auth: EmbyAuth, userId: String, query: Map<String, Any?>): ItemsResponseDto<BaseItemDto> = unsupported()

        override suspend fun getUserItems(auth: EmbyAuth, userId: String, query: Map<String, Any?>): ItemsResponseDto<BaseItemDto> = unsupported()

        override suspend fun getUserItem(auth: EmbyAuth, userId: String, itemId: String, query: Map<String, Any?>): BaseItemDto? = unsupported()

        override suspend fun getItemPeople(auth: EmbyAuth, itemId: String, query: Map<String, Any?>): ItemsResponseDto<PersonDto> = unsupported()

        override suspend fun getSimilarItems(auth: EmbyAuth, itemId: String, query: Map<String, Any?>): ItemsResponseDto<BaseItemDto> = unsupported()

        override suspend fun getShowSeasons(auth: EmbyAuth, seriesId: String, query: Map<String, Any?>): ItemsResponseDto<BaseItemDto> = unsupported()

        override suspend fun getShowEpisodes(auth: EmbyAuth, seriesId: String, query: Map<String, Any?>): ItemsResponseDto<BaseItemDto> = unsupported()

        override suspend fun getNextUp(auth: EmbyAuth, query: Map<String, Any?>): ItemsResponseDto<BaseItemDto> = unsupported()

        override suspend fun getItemWithChapters(auth: EmbyAuth, userId: String, itemId: String): BaseItemDto? = unsupported()

        override suspend fun getItemWithUserData(auth: EmbyAuth, userId: String, itemId: String): BaseItemDto? = unsupported()

        override suspend fun setItemPlayed(auth: EmbyAuth, userId: String, itemId: String): EmbyItemUserDataDto = unsupported()

        override suspend fun unsetItemPlayed(auth: EmbyAuth, userId: String, itemId: String): EmbyItemUserDataDto = unsupported()

        override suspend fun setItemFavorite(auth: EmbyAuth, userId: String, itemId: String): EmbyItemUserDataDto = unsupported()

        override suspend fun unsetItemFavorite(auth: EmbyAuth, userId: String, itemId: String): EmbyItemUserDataDto = unsupported()

        override suspend fun getPlaybackInfo(auth: EmbyAuth, itemId: String, payload: PlaybackInfoRequestDto): PlaybackInfoResponseDto = unsupported()

        override suspend fun reportPlaybackStarted(auth: EmbyAuth, payload: PlaybackProgressPayloadDto) = unsupported()

        override suspend fun reportPlaybackProgress(auth: EmbyAuth, payload: PlaybackProgressPayloadDto) = unsupported()

        override suspend fun reportPlaybackStopped(auth: EmbyAuth, payload: PlaybackProgressPayloadDto) = unsupported()
    }

    @Test
    fun refresh_probeSucceedsWithMatchingId_installsMapping() = runTest {
        val api = FakeSystemInfoApi(
            systemInfo = SystemInfoDto(Id = "srv-1", LocalAddress = "http://192.168.1.10:8096/"),
            probeResult = PublicSystemInfoDto(Id = "srv-1"),
        )

        ServerAddressResolver(api).refresh(httpSession)

        assertEquals(
            "http://192.168.1.10:8096",
            ServerAddressRegistry.effectiveBaseUrl(httpSession.serverUrl),
        )
        assertEquals("http://192.168.1.10:8096", api.probedBaseUrl)
    }

    @Test
    fun refresh_pluralAddressesField_usedWhenSingularAbsent() = runTest {
        // Emby 4.8+ 只给复数数组字段
        val api = FakeSystemInfoApi(
            systemInfo = SystemInfoDto(Id = "srv-1", LocalAddresses = listOf("http://192.168.1.10:8096")),
            probeResult = PublicSystemInfoDto(Id = "srv-1"),
        )

        ServerAddressResolver(api).refresh(httpSession)

        assertEquals(
            "http://192.168.1.10:8096",
            ServerAddressRegistry.effectiveBaseUrl(httpSession.serverUrl),
        )
    }

    @Test
    fun refresh_unreachableFirstLocalAddress_triesNextCandidate() = runTest {
        val api = object : FakeSystemInfoApi(
            systemInfo = SystemInfoDto(
                Id = "srv-1",
                LocalAddresses = listOf(
                    "http://192.168.1.10:8096",
                    "http://10.0.0.2:8096",
                ),
            ),
            probeResult = PublicSystemInfoDto(Id = "srv-1"),
        ) {
            override suspend fun probePublicSystemInfo(baseUrl: String): PublicSystemInfoDto {
                if (baseUrl.contains("192.168.1.10")) throw IOException("first address unavailable")
                return super.probePublicSystemInfo(baseUrl)
            }
        }

        ServerAddressResolver(api).refresh(httpSession)

        assertEquals("http://10.0.0.2:8096", ServerAddressRegistry.effectiveBaseUrl(httpSession.serverUrl))
        assertEquals("http://10.0.0.2:8096", api.probedBaseUrl)
    }

    @Test
    fun refresh_httpsConfiguredAndHttpLocalAddress_staysOnConfiguredWithoutProbe() = runTest {
        ServerAddressRegistry.update(session.serverUrl, "http://192.168.1.10:8096")
        val api = FakeSystemInfoApi(
            systemInfo = SystemInfoDto(Id = "srv-1", LocalAddress = "http://192.168.1.10:8096"),
            probeResult = PublicSystemInfoDto(Id = "srv-1"),
        )

        ServerAddressResolver(api).refresh(session)

        assertEquals(session.serverUrl, ServerAddressRegistry.effectiveBaseUrl(session.serverUrl))
        assertNull(api.probedBaseUrl)
    }

    @Test
    fun refresh_idMismatch_staysOnConfigured() = runTest {
        // 内网候选地址被另一台服务器占用：Id 不符绝不切换（凭据安全边界）
        val api = FakeSystemInfoApi(
            systemInfo = SystemInfoDto(Id = "srv-1", LocalAddress = "http://192.168.1.10:8096"),
            probeResult = PublicSystemInfoDto(Id = "another-server"),
        )

        ServerAddressResolver(api).refresh(session)

        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl(session.serverUrl),
        )
    }

    @Test
    fun refresh_probeUnreachable_staysOnConfiguredAndClearsStaleMapping() = runTest {
        // 先有旧映射（曾在内网），网络变化后探测不可达：必须清除旧映射回退配置地址
        ServerAddressRegistry.update(session.serverUrl, "http://192.168.1.10:8096")
        val api = FakeSystemInfoApi(
            systemInfo = SystemInfoDto(Id = "srv-1", LocalAddress = "http://192.168.1.10:8096"),
            probeResult = null,
        )

        ServerAddressResolver(api).refresh(session)

        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl(session.serverUrl),
        )
    }

    @Test
    fun refresh_localAddressSameOrigin_noMapping() = runTest {
        // 用户配置的本来就是内网地址：同源不建映射
        val api = FakeSystemInfoApi(
            systemInfo = SystemInfoDto(Id = "srv-1", LocalAddress = "https://public.example.com/"),
            probeResult = PublicSystemInfoDto(Id = "srv-1"),
        )

        ServerAddressResolver(api).refresh(session)

        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl(session.serverUrl),
        )
    }

    @Test
    fun refresh_noLocalAddress_noMapping() = runTest {
        val api = FakeSystemInfoApi(
            systemInfo = SystemInfoDto(Id = "srv-1"),
            probeResult = PublicSystemInfoDto(Id = "srv-1"),
        )

        ServerAddressResolver(api).refresh(session)

        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl(session.serverUrl),
        )
    }

    @Test
    fun refresh_systemInfoFails_staysOnConfigured() = runTest {
        val api = FakeSystemInfoApi(systemInfo = null)

        ServerAddressResolver(api).refresh(session)

        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl(session.serverUrl),
        )
    }

    @Test
    fun invalidate_clearsAllMappings() = runTest {
        ServerAddressRegistry.update(session.serverUrl, "http://192.168.1.10:8096")

        ServerAddressResolver(FakeSystemInfoApi()).invalidate()

        assertEquals(
            "https://public.example.com",
            ServerAddressRegistry.effectiveBaseUrl(session.serverUrl),
        )
    }

    @Test
    fun invalidate_whileProbeInFlight_cannotRestoreOldMapping() = runTest {
        val api = BlockingProbeApi(
            systemInfo = SystemInfoDto(Id = "srv-1", LocalAddress = "http://192.168.1.10:8096"),
            probeResult = PublicSystemInfoDto(Id = "srv-1"),
        )
        val resolver = ServerAddressResolver(api)
        val refreshJob = launch { resolver.refresh(httpSession) }

        api.probeStarted.await()
        resolver.invalidate()
        api.releaseProbe.complete(Unit)
        refreshJob.join()

        assertEquals(httpSession.serverUrl, ServerAddressRegistry.effectiveBaseUrl(httpSession.serverUrl))
    }

    private class BlockingProbeApi(
        systemInfo: SystemInfoDto,
        probeResult: PublicSystemInfoDto,
    ) : FakeSystemInfoApi(systemInfo, probeResult) {
        val probeStarted = CompletableDeferred<Unit>()
        val releaseProbe = CompletableDeferred<Unit>()

        override suspend fun probePublicSystemInfo(baseUrl: String): PublicSystemInfoDto {
            probeStarted.complete(Unit)
            releaseProbe.await()
            return super.probePublicSystemInfo(baseUrl)
        }
    }

    @Test
    fun repository_resumableSeriesBackfill_ignoresUnplayedEpisodesAndClearsOnPlayedToggle() = runTest {
        var episodesDto = listOf(
            BaseItemDto(
                Id = "ep-unplayed",
                Name = "第1集",
                Type = "Episode",
                SeriesId = "series-1",
                SeriesName = "未播剧集",
                UserData = EmbyItemUserDataDto(Played = false, PlaybackPositionTicks = 0L),
            ),
        )
        val seriesDto = BaseItemDto(
            Id = "series-1",
            Name = "未播剧集",
            Type = "Series",
            UserData = EmbyItemUserDataDto(Played = false),
        )
        val api = object : FakeSystemInfoApi() {
            override suspend fun getShowEpisodes(
                auth: EmbyAuth,
                seriesId: String,
                query: Map<String, Any?>,
            ): ItemsResponseDto<BaseItemDto> = ItemsResponseDto(Items = episodesDto, TotalRecordCount = episodesDto.size)

            override suspend fun getUserItems(
                auth: EmbyAuth,
                userId: String,
                query: Map<String, Any?>,
            ): ItemsResponseDto<BaseItemDto> = ItemsResponseDto(Items = listOf(seriesDto), TotalRecordCount = 1)

            override suspend fun unsetItemPlayed(
                auth: EmbyAuth,
                userId: String,
                itemId: String,
            ): EmbyItemUserDataDto = EmbyItemUserDataDto(Played = false)
        }
        val repo = EmbyRepositoryImpl(embyApi = api, deviceId = "dev-1", appVersion = BuildConfig.VERSION_NAME)

        // 1. 浏览未播放剧集的单集列表（played=false, ticks=0）不得污染剧集海报状态
        repo.getShowEpisodes(httpSession, "series-1", emptyMap())
        val unplayedSeries = repo.getUserItems(httpSession, emptyMap()).items.single()
        assertEquals(null, unplayedSeries.userData?.playedPercentage)

        // 2. 单集产生真实部分播放进度（12%）后，所属剧集海报自动回填 12% 进度
        episodesDto = listOf(
            BaseItemDto(
                Id = "ep-unplayed",
                Name = "第1集",
                Type = "Episode",
                SeriesId = "series-1",
                SeriesName = "未播剧集",
                UserData = EmbyItemUserDataDto(Played = false, PlayedPercentage = 12.0),
            ),
        )
        repo.getShowEpisodes(httpSession, "series-1", emptyMap())
        val inProgressSeries = repo.getUserItems(httpSession, emptyMap()).items.single()
        assertEquals(12.0, inProgressSeries.userData?.playedPercentage)

        // 3. 切换已播/未播状态后清空该账号的续看进度缓存，避免残留旧进度
        repo.setItemPlayedState(httpSession, "ep-unplayed", played = false)
        val clearedSeries = repo.getUserItems(httpSession, emptyMap()).items.single()
        assertEquals(null, clearedSeries.userData?.playedPercentage)
    }
}
