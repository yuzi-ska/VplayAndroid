/*
 * 创建时间：2026-06-21 12:00:00
 *
 * Emby API 接口契约：所有 Emby 端点集中声明，单一收敛点。
 *
 * 设计原则：
 * - 所有方法都是 suspend
 * - 返回 DTO（让 Repository 层做 toDomain 转换）
 * - 方法签名对齐 client.ts 的 EmbyClient
 * - 路径严格对齐 client.ts（Users/AuthenticateByName、Users/{uid}/Views 等）
 *
 * 端点列表（按 client.ts 顺序）：
 * - authenticateByName → Users/AuthenticateByName (POST)
 * - getUserViews → Users/{uid}/Views (GET)
 * - getLatestItems → Users/{uid}/Items/Latest (GET)
 * - getResumeItems → Users/{uid}/Items/Resume (GET)
 * - getUserItems → Users/{uid}/Items (GET)
 * - getUserItem → Users/{uid}/Items/{itemId} (GET)
 * - getItemPeople → Items/{itemId}/People (GET)
 * - getSimilarItems → Items/{itemId}/Similar (GET)
 * - getShowSeasons → Shows/{seriesId}/Seasons (GET)
 * - getShowEpisodes → Shows/{seriesId}/Episodes (GET)
 * - getNextUp → Shows/NextUp (GET)
 * - setItemPlayedState → Users/{uid}/PlayedItems/{itemId} (POST/DELETE)
 * - setItemFavoriteState → Users/{uid}/FavoriteItems/{itemId} (POST/DELETE)
 * - getPlaybackInfo → Items/{itemId}/PlaybackInfo (POST)
 * - reportPlaybackStarted → Sessions/Playing (POST)
 * - reportPlaybackProgress → Sessions/Playing/Progress (POST)
 * - reportPlaybackStopped → Sessions/Playing/Stopped (POST)
 * - getSystemInfo → System/Info (GET，内网直连探测)
 * - probePublicSystemInfo → System/Info/Public (GET，免认证短超时探测)
 */

package com.vplay.android.data.emby

import com.vplay.android.data.emby.dto.ThumbnailSetDto
import com.vplay.android.core.network.EmbyAuth
import com.vplay.android.data.emby.dto.AuthenticateByNameResultDto
import com.vplay.android.data.emby.dto.AuthenticateUserByNameDto
import com.vplay.android.data.emby.dto.BaseItemDto
import com.vplay.android.data.emby.dto.ChapterInfoDto
import com.vplay.android.data.emby.dto.EmbyItemUserDataDto
import com.vplay.android.data.emby.dto.ItemsResponseDto
import com.vplay.android.data.emby.dto.PersonDto
import com.vplay.android.data.emby.dto.PlaybackInfoRequestDto
import com.vplay.android.data.emby.dto.PlaybackInfoResponseDto
import com.vplay.android.data.emby.dto.PlaybackProgressPayloadDto
import com.vplay.android.data.emby.dto.PublicSystemInfoDto
import com.vplay.android.data.emby.dto.SystemInfoDto
import com.vplay.android.data.emby.dto.ViewDto

interface EmbyApi {

    suspend fun getThumbnailSet(
        auth: EmbyAuth,
        itemId: String,
        mediaSourceId: String?,
    ): ThumbnailSetDto?

    /**
     * 用户名密码认证
     */
    suspend fun authenticateByName(
        serverUrl: String,
        authorizationHeader: String,
        payload: AuthenticateUserByNameDto
    ): AuthenticateByNameResultDto

    /**
     * 获取用户的媒体库视图列表
     */
    suspend fun getUserViews(
        auth: EmbyAuth,
        userId: String
    ): ItemsResponseDto<ViewDto>

    /**
     * 获取最新添加的媒体项
     */
    suspend fun getLatestItems(
        auth: EmbyAuth,
        userId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto>

    /**
     * 获取继续观看的媒体项
     */
    suspend fun getResumeItems(
        auth: EmbyAuth,
        userId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto>

    /**
     * 获取用户媒体项列表（分页）
     */
    suspend fun getUserItems(
        auth: EmbyAuth,
        userId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto>

    /**
     * 获取单个媒体项详情
     */
    suspend fun getUserItem(
        auth: EmbyAuth,
        userId: String,
        itemId: String,
        query: Map<String, Any?>
    ): BaseItemDto?

    /**
     * 获取媒体项的人员列表
     */
    suspend fun getItemPeople(
        auth: EmbyAuth,
        itemId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<PersonDto>

    /**
     * 获取相似媒体项
     */
    suspend fun getSimilarItems(
        auth: EmbyAuth,
        itemId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto>

    /**
     * 获取剧集的所有季
     */
    suspend fun getShowSeasons(
        auth: EmbyAuth,
        seriesId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto>

    /**
     * 获取剧集/季的所有集
     */
    suspend fun getShowEpisodes(
        auth: EmbyAuth,
        seriesId: String,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto>

    /**
     * 获取"接下来看"列表
     */
    suspend fun getNextUp(
        auth: EmbyAuth,
        query: Map<String, Any?>
    ): ItemsResponseDto<BaseItemDto>

    /**
     * 获取媒体项的章节列表
     *
     * 实现说明：通过 getUserItem 加 Fields=Chapters 获取
     */
    suspend fun getItemWithChapters(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): BaseItemDto?

    /**
     * 获取媒体项的用户数据
     *
     * 实现说明：通过 getUserItem 加 Fields=UserData 获取
     */
    suspend fun getItemWithUserData(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): BaseItemDto?

    /**
     * 设置媒体项的已观看状态（POST）
     */
    suspend fun setItemPlayed(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): EmbyItemUserDataDto

    /**
     * 取消媒体项的已观看状态（DELETE）
     */
    suspend fun unsetItemPlayed(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): EmbyItemUserDataDto

    /**
     * 添加媒体项到收藏（POST）
     */
    suspend fun setItemFavorite(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): EmbyItemUserDataDto

    /**
     * 从收藏移除媒体项（DELETE）
     */
    suspend fun unsetItemFavorite(
        auth: EmbyAuth,
        userId: String,
        itemId: String
    ): EmbyItemUserDataDto

    /**
     * 获取播放信息
     */
    suspend fun getPlaybackInfo(
        auth: EmbyAuth,
        itemId: String,
        payload: PlaybackInfoRequestDto
    ): PlaybackInfoResponseDto

    /**
     * 上报播放开始
     */
    suspend fun reportPlaybackStarted(
        auth: EmbyAuth,
        payload: PlaybackProgressPayloadDto
    )

    /**
     * 上报播放进度
     */
    suspend fun reportPlaybackProgress(
        auth: EmbyAuth,
        payload: PlaybackProgressPayloadDto
    )

    /**
     * 上报播放停止
     */
    suspend fun reportPlaybackStopped(
        auth: EmbyAuth,
        payload: PlaybackProgressPayloadDto
    )

    /**
     * 获取服务器信息（认证）：内网直连探测用，取 LocalAddress 与服务器 Id
     */
    suspend fun getSystemInfo(auth: EmbyAuth): SystemInfoDto

    /**
     * 免认证探测候选地址是否为同一台服务器：短超时，仅用于内网可达性判定
     */
    suspend fun probePublicSystemInfo(baseUrl: String): PublicSystemInfoDto
}
