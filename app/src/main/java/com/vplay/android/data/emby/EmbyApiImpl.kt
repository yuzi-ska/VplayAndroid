/*
 * 创建时间：2026-06-21 12:00:00
 *
 * Emby API 实现：OkHttp 实现，单一收敛点。
 *
 * 设计原则：
 * - 构造注入 OkHttpClient + AppJson + deviceId + appVersion
 * - 每个请求用 Request.Builder().url(...).method(...).embyAuth(...) 贴认证
 * - 认证头统一由 buildMediaBrowserAuthHeader 生成
 * - GET：拼 URL + query；POST：body 用 AppJson.encodeToString
 * - 响应：!response.isSuccessful 抛 EmbyHttpException(path, code)；
 *   204 返回空（或空 DTO）；否则 AppJson.decodeFromString<DTO>(body)
 * - 路径严格对齐 client.ts
 */

package com.vplay.android.data.emby

import com.vplay.android.data.emby.dto.ThumbnailSetDto
import com.vplay.android.core.network.EmbyAuth
import com.vplay.android.core.network.EmbyHttpException
import com.vplay.android.core.network.OkHttpFactory
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.core.network.embyAuth
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.core.util.UrlUtil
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
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

// 异常/恶意服务端可能返回超大响应：解码前先设读取上限，避免整段读进字符串撑爆堆
internal const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024

class EmbyApiImpl(
    private val okHttpClient: OkHttpClient,
    private val appJson: AppJson,
    private val deviceId: String,
    private val appVersion: String,
    // 会话失效回调：带 token 的已认证请求收到 401 时上报该 token。
    // Emby 禁用用户会吊销 access token，重新启用后旧 token 仍永久 401，必须由 App 层重新认证。
    private val onAuthExpired: (String) -> Unit = {},
) : EmbyApi {

    private val jsonMediaType = "application/json".toMediaType()

    // 内网可达性探测专用短超时 client：不在内网时 2s 快速失败，不拖 15s 主超时
    private val probeOkHttpClient: OkHttpClient by lazy { OkHttpFactory.createProbe(okHttpClient) }

    // 所有认证请求的 base URL 统一经内网直连注册表解析：有已验证映射走内网，否则原配置地址
    private fun resolvedBaseUrl(auth: EmbyAuth): String =
        ServerAddressRegistry.effectiveBaseUrl(auth.serverUrl)

    // region Authentication

    override suspend fun getThumbnailSet(
        auth: EmbyAuth,
        itemId: String,
        mediaSourceId: String?,
    ): ThumbnailSetDto? {
        val path = "Items/${UrlUtil.encodeUriComponent(itemId)}/ThumbnailSet"
        val url = UrlUtil.appendQueryParams(
            "${resolvedBaseUrl(auth)}/$path",
            mapOf("MediaSourceId" to mediaSourceId, "Width" to 320),
        )
        val request = Request.Builder().url(url).get().embyAuth(auth.withMediaBrowserHeader()).build()
        return executeRequest(request) { response ->
            when (response.code) {
                // 无索引是终端事实，必须和「索引里的帧」区分开：空 DTO 会让 UI 误以为还有数据在路上
                204, 404 -> null
                else -> {
                    if (!response.isSuccessful) throw EmbyHttpException(path, response.code, null)
                    // 八小时、十秒一帧的索引约数百 KB；异常响应不能无界占用播放内存。
                    val source = response.body.source()
                    if (source.request(1_048_577)) throw IOException("Thumbnail index exceeds 1 MiB")
                    // 200 + 空数组 = 服务端没有这个条目的 trickplay 索引，同样按无索引处理
                    appJson.decodeFromString<ThumbnailSetDto>(source.readUtf8())
                        .takeIf { it.Thumbnails.isNotEmpty() }
                }
            }
        }
    }

    override suspend fun authenticateByName(
        serverUrl: String,
        authorizationHeader: String,
        payload: AuthenticateUserByNameDto
    ): AuthenticateByNameResultDto {
        val normalizedServerUrl = UrlUtil.normalizeServerUrl(serverUrl)
        val path = "Users/AuthenticateByName"
        val url = "$normalizedServerUrl/$path"
        val body = appJson.encodeToString(payload).toRequestBody(jsonMediaType)

        val request = Request.Builder()
            .url(url)
            .post(body)
            .embyAuth(EmbyAuth(serverUrl = normalizedServerUrl, authorizationHeader = authorizationHeader))
            .build()

        return executeJson(request, path)
    }

    private fun throwHttpException(path: String, response: Response): Nothing {
        val body = readBoundedBody(response).ifBlank { null }
        throw EmbyHttpException(path, response.code, body)
    }

    // endregion

    // region User Views & Items

    override suspend fun getUserViews(
        auth: EmbyAuth,
        userId: String
    ): ItemsResponseDto<ViewDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/Views"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", emptyMap())

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun getLatestItems(
        auth: EmbyAuth,
        userId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/Items/Latest"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        // Latest 端点在不同 Emby 服务端/代理下可能返回裸数组 [{...}] 或信封 {Items:[...],TotalRecordCount}
        // 标准规范是裸数组，但存在异构服务端返回信封；按首字符兼容两种，避免格式不匹配导致主页整屏崩溃
        return executeRequest(request) { response ->
            if (!response.isSuccessful) {
                throwHttpException(path, response)
            }
            val body = readBoundedBody(response)
                .ifEmpty { throw EmbyHttpException(path, response.code, "Empty body") }
            if (body.trimStart().startsWith("[")) {
                val items: List<BaseItemDto> = appJson.decodeFromString(body)
                ItemsResponseDto(Items = items, TotalRecordCount = items.size)
            } else {
                appJson.decodeFromString<ItemsResponseDto<BaseItemDto>>(body)
            }
        }
    }

    override suspend fun getResumeItems(
        auth: EmbyAuth,
        userId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/Items/Resume"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun getUserItems(
        auth: EmbyAuth,
        userId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/Items"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun getUserItem(
        auth: EmbyAuth,
        userId: String,
        itemId: String,
        query: Map<String, Any?>
    ): BaseItemDto? {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/Items/${UrlUtil.encodeUriComponent(itemId)}"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeRequest(request) { response ->
            if (response.code == 404) {
                null
            } else {
                handleResponse(response, path)
            }
        }
    }

    // endregion

    // region People & Similar

    override suspend fun getItemPeople(
        auth: EmbyAuth,
        itemId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<PersonDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Items/${UrlUtil.encodeUriComponent(itemId)}/People"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun getSimilarItems(
        auth: EmbyAuth,
        itemId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Items/${UrlUtil.encodeUriComponent(itemId)}/Similar"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    // endregion

    // region Shows

    override suspend fun getShowSeasons(
        auth: EmbyAuth,
        seriesId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Shows/${UrlUtil.encodeUriComponent(seriesId)}/Seasons"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun getShowEpisodes(
        auth: EmbyAuth,
        seriesId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Shows/${UrlUtil.encodeUriComponent(seriesId)}/Episodes"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun getNextUp(
        auth: EmbyAuth,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto> {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Shows/NextUp"
        val url = UrlUtil.appendQueryParams("$normalizedServerUrl/$path", query)

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    // endregion

    // region UserData & Chapters

    override suspend fun getItemWithChapters(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): BaseItemDto? {
        return getUserItem(auth, userId, itemId, mapOf("Fields" to "Chapters"))
    }

    override suspend fun getItemWithUserData(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): BaseItemDto? {
        return getUserItem(auth, userId, itemId, mapOf("Fields" to "UserData"))
    }

    // endregion

    // region Played & Favorite State

    override suspend fun setItemPlayed(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): EmbyItemUserDataDto {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/PlayedItems/${UrlUtil.encodeUriComponent(itemId)}"
        val url = "$normalizedServerUrl/$path"

        val request = Request.Builder()
            .url(url)
            .post("".toRequestBody(null))
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun unsetItemPlayed(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): EmbyItemUserDataDto {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/PlayedItems/${UrlUtil.encodeUriComponent(itemId)}"
        val url = "$normalizedServerUrl/$path"

        val request = Request.Builder()
            .url(url)
            .delete()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun setItemFavorite(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): EmbyItemUserDataDto {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/FavoriteItems/${UrlUtil.encodeUriComponent(itemId)}"
        val url = "$normalizedServerUrl/$path"

        val request = Request.Builder()
            .url(url)
            .post("".toRequestBody(null))
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun unsetItemFavorite(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): EmbyItemUserDataDto {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Users/${UrlUtil.encodeUriComponent(userId)}/FavoriteItems/${UrlUtil.encodeUriComponent(itemId)}"
        val url = "$normalizedServerUrl/$path"

        val request = Request.Builder()
            .url(url)
            .delete()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    // endregion

    // region PlaybackInfo

    override suspend fun getPlaybackInfo(
        auth: EmbyAuth,
        itemId: String,
        payload: PlaybackInfoRequestDto
    ): PlaybackInfoResponseDto {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Items/${UrlUtil.encodeUriComponent(itemId)}/PlaybackInfo"
        val url = "$normalizedServerUrl/$path"
        val body = appJson.encodeToString(payload).toRequestBody(jsonMediaType)

        val request = Request.Builder()
            .url(url)
            .post(body)
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    // endregion

    // region Playback Reporting

    override suspend fun reportPlaybackStarted(
        auth: EmbyAuth,
        payload: PlaybackProgressPayloadDto
    ) {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Sessions/Playing"
        val url = "$normalizedServerUrl/$path"
        val body = appJson.encodeToString(payload).toRequestBody(jsonMediaType)

        val request = Request.Builder()
            .url(url)
            .post(body)
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        executeVoid(request, path)
    }

    override suspend fun reportPlaybackProgress(
        auth: EmbyAuth,
        payload: PlaybackProgressPayloadDto
    ) {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Sessions/Playing/Progress"
        val url = "$normalizedServerUrl/$path"
        val body = appJson.encodeToString(payload).toRequestBody(jsonMediaType)

        val request = Request.Builder()
            .url(url)
            .post(body)
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        executeVoid(request, path)
    }

    override suspend fun reportPlaybackStopped(
        auth: EmbyAuth,
        payload: PlaybackProgressPayloadDto
    ) {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "Sessions/Playing/Stopped"
        val url = "$normalizedServerUrl/$path"
        val body = appJson.encodeToString(payload).toRequestBody(jsonMediaType)

        val request = Request.Builder()
            .url(url)
            .post(body)
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        executeVoid(request, path)
    }

    // endregion

    // region System Info（内网直连探测）

    override suspend fun getSystemInfo(auth: EmbyAuth): SystemInfoDto {
        val normalizedServerUrl = resolvedBaseUrl(auth)
        val path = "System/Info"
        val url = "$normalizedServerUrl/$path"

        val request = Request.Builder()
            .url(url)
            .get()
            .embyAuth(auth.withMediaBrowserHeader())
            .build()

        return executeJson(request, path)
    }

    override suspend fun probePublicSystemInfo(baseUrl: String): PublicSystemInfoDto {
        val normalizedBaseUrl = UrlUtil.normalizeServerUrl(baseUrl)
        val path = "System/Info/Public"
        val url = "$normalizedBaseUrl/$path"

        // 免认证 + 短超时：探测候选内网地址是否可达且为同一台服务器，不携带任何凭据
        val request = Request.Builder()
            .url(url)
            .get()
            .build()

        return executeJson(request, path, probeOkHttpClient)
    }

    // endregion

    // region Request Execution

    private suspend inline fun <reified T> executeJson(
        request: Request,
        path: String,
        client: OkHttpClient = okHttpClient,
    ): T {
        return executeRequest(request, client) { response ->
            handleResponse(response, path)
        }
    }

    private suspend fun executeVoid(request: Request, path: String) {
        executeRequest(request, okHttpClient) { response ->
            handleVoidResponse(response, path)
        }
    }

    private suspend fun <T> executeRequest(
        request: Request,
        client: OkHttpClient = okHttpClient,
        block: (Response) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        // 响应读体和解码完成前不恢复协程，取消始终能关闭在途连接。
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                // 只有带 token 的请求才代表已登录会话失效；登录探针（无 token）的 401 是凭据错误
                if (response.code == 401) {
                    request.tag(EmbyAuth::class.java)?.accessToken?.let(onAuthExpired)
                }
                try {
                    val value = response.use {
                        if (continuation.isCancelled) return
                        block(it)
                    }
                    continuation.resume(value)
                } catch (e: Exception) {
                    if (!continuation.isCancelled) continuation.resumeWithException(e)
                }
            }
        })
    }

    // endregion

    // region Response Handling

    private inline fun <reified T> handleResponse(response: Response, path: String): T {
        if (!response.isSuccessful) {
            throwHttpException(path, response)
        }
        // 204 No Content 是正常响应，对于非空类型返回默认值或抛异常
        if (response.code == 204) {
            val body = readBoundedBody(response).ifEmpty { "" }
            if (body.isNotEmpty()) {
                return appJson.decodeFromString(body)
            }
            // 对于 Unit 类型可以返回 Unit，但我们的 Api 设计 204 只用于 void 返回
            throw EmbyHttpException(path, 204, "No content")
        }
        val body = readBoundedBody(response).ifEmpty { throw EmbyHttpException(path, response.code, "Empty body") }
        return appJson.decodeFromString(body)
    }

    /** 有界读取响应体：超上限直接失败，不把超大内容读进内存 */
    private fun readBoundedBody(response: Response): String {
        val source = response.body.source()
        // request(n) 只探测缓冲区能否凑满 n 字节，不会把整段响应读入
        if (source.request(MAX_RESPONSE_BYTES + 1)) {
            throw IOException("Response body exceeds ${MAX_RESPONSE_BYTES / (1024 * 1024)} MiB")
        }
        return source.readUtf8()
    }

    private fun handleVoidResponse(response: Response, path: String) {
        if (!response.isSuccessful) {
            throwHttpException(path, response)
        }
        // 204 是正常的，不抛异常
    }

    // endregion

    // region Helpers

    private fun EmbyAuth.withMediaBrowserHeader(): EmbyAuth {
        val authHeader = EmbyUrlBuilder.buildMediaBrowserAuthHeader(
            deviceId = deviceId,
            appVersion = appVersion,
            token = accessToken
        )
        return copy(authorizationHeader = authHeader)
    }

    // endregion
}
