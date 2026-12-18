/*
 * 创建时间：2026-06-21 12:00:00
 *
 * Emby 仓储接口契约：定义所有 Emby 业务操作，方法对齐 client.ts 的 EmbyClient。
 *
 * 设计原则：
 * - 纯 Kotlin 接口，不依赖 Android/OkHttp/序列化框架
 * - suspend 函数，所有网络操作都是异步的
 * - 返回 domain 模型（不是 DTO）
 * - query 参数使用 Map<String, Any?>，保持灵活性
 *
 * 方法对应关系：
 * - authenticateByName → EmbyClient.authenticateByName
 * - getUserViews → EmbyClient.getUserViews
 * - getLatestItems → EmbyClient.getLatestItems
 * - getResumeItems → EmbyClient.getResumeItems
 * - getUserItems → EmbyClient.getUserItems
 * - getUserItem → EmbyClient.getUserItem
 * - getItemPeople → EmbyClient.getItemPeople
 * - getSimilarItems → EmbyClient.getSimilarItems
 * - getShowEpisodes → EmbyClient.getShowEpisodes
 * - getShowSeasons → EmbyClient.getShowSeasons
 * - getNextUp → EmbyClient.getNextUp
 * - getItemUserData → EmbyClient.getItemUserData
 * - getItemChapters → EmbyClient.getItemChapters
 * - setItemPlayedState → EmbyClient.setItemPlayedState
 * - setItemFavoriteState → EmbyClient.setItemFavoriteState
 * - getPlaybackInfo → EmbyClient.getPlaybackInfo
 * - reportPlaybackStarted → EmbyClient.reportPlaybackStarted
 * - reportPlaybackProgress → EmbyClient.reportPlaybackProgress
 * - reportPlaybackStopped → EmbyClient.reportPlaybackStopped
 */

package com.vplay.android.domain.repository

import com.vplay.android.domain.model.SeekThumbnails
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.DeviceProfile
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.PersonDetail
import com.vplay.android.domain.model.PersonWorkType
import com.vplay.android.domain.model.PlaybackInfo
import com.vplay.android.domain.model.PlaybackReport
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.domain.model.View

interface EmbyRepository {

    suspend fun getSeekThumbnails(
        session: EmbySession,
        itemId: String,
        mediaSourceId: String?,
    ): SeekThumbnails?

    /**
     * 用户名密码认证
     *
     * @param serverUrl 服务器地址
     * @param username 用户名
     * @param password 密码（可选）
     * @return 认证后的会话信息
     */
    suspend fun authenticateByName(
        serverUrl: String,
        username: String,
        password: String? = null
    ): EmbySession

    /**
     * 获取用户的媒体库视图列表
     *
     * @param session 会话信息
     * @return 视图列表
     */
    suspend fun getUserViews(session: EmbySession): List<View>

    /**
     * 获取最新添加的媒体项
     *
     * @param session 会话信息
     * @param query 查询参数（如 ParentId、Limit 等）
     * @return 最新媒体项列表
     */
    suspend fun getLatestItems(
        session: EmbySession,
        query: Map<String, Any?> = emptyMap()
    ): List<BaseItem>

    /**
     * 获取继续观看的媒体项
     *
     * @param session 会话信息
     * @param query 查询参数
     * @return 继续观看列表
     */
    suspend fun getResumeItems(
        session: EmbySession,
        query: Map<String, Any?> = emptyMap()
    ): List<BaseItem>

    /**
     * 获取用户媒体项列表（分页）
     *
     * @param session 会话信息
     * @param query 查询参数（如 ParentId、SortBy、StartIndex、Limit、Fields 等）
     * @return 分页结果
     */
    suspend fun getUserItems(
        session: EmbySession,
        query: Map<String, Any?> = emptyMap()
    ): ItemsPage<BaseItem>

    /**
     * 获取单个媒体项详情
     *
     * @param session 会话信息
     * @param itemId 媒体项 ID
     * @param query 查询参数（如 Fields）
     * @return 媒体项详情
     */
    suspend fun getUserItem(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?> = emptyMap()
    ): BaseItem?

    /**
     * 获取媒体项的人员列表
     *
     * @param session 会话信息
     * @param itemId 媒体项 ID
     * @param query 查询参数
     * @return 人员列表
     */
    suspend fun getItemPeople(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?> = emptyMap()
    ): List<Person>

    /**
     * 获取相似媒体项
     *
     * @param session 会话信息
     * @param itemId 媒体项 ID
     * @param query 查询参数
     * @return 相似媒体项列表
     */
    suspend fun getSimilarItems(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?> = emptyMap()
    ): List<BaseItem>

    /**
     * 获取剧集的所有季
     *
     * @param session 会话信息
     * @param seriesId 剧集 ID
     * @param query 查询参数
     * @return 季列表
     */
    suspend fun getShowSeasons(
        session: EmbySession,
        seriesId: String,
        query: Map<String, Any?> = emptyMap()
    ): List<BaseItem>

    /**
     * 获取剧集/季的所有集
     *
     * @param session 会话信息
     * @param seriesId 剧集 ID
     * @param query 查询参数（如 SeasonId 筛选某一季）
     * @return 集列表
     */
    suspend fun getShowEpisodes(
        session: EmbySession,
        seriesId: String,
        query: Map<String, Any?> = emptyMap()
    ): ItemsPage<BaseItem>

    /**
     * 获取"接下来看"列表
     *
     * @param session 会话信息
     * @param query 查询参数
     * @return 接下来看列表
     */
    suspend fun getNextUp(
        session: EmbySession,
        query: Map<String, Any?> = emptyMap()
    ): ItemsPage<BaseItem>

    /**
     * 获取媒体项的用户数据（播放进度、收藏状态等）
     *
     * @param session 会话信息
     * @param itemId 媒体项 ID
     * @return 用户数据
     */
    suspend fun getItemUserData(
        session: EmbySession,
        itemId: String
    ): UserItemData

    /**
     * 获取媒体项的章节列表
     *
     * @param session 会话信息
     * @param itemId 媒体项 ID
     * @return 章节列表（已按 startPositionTicks 排序）
     */
    suspend fun getItemChapters(
        session: EmbySession,
        itemId: String
    ): List<Chapter>

    /**
     * 设置媒体项的已观看状态
     *
     * @param session 会话信息
     * @param itemId 媒体项 ID
     * @param played true=标记已观看，false=取消标记
     * @return 更新后的用户数据
     */
    suspend fun setItemPlayedState(
        session: EmbySession,
        itemId: String,
        played: Boolean
    ): UserItemData

    /**
     * 设置媒体项的收藏状态
     *
     * @param session 会话信息
     * @param itemId 媒体项 ID
     * @param favorite true=添加收藏，false=取消收藏
     * @return 更新后的用户数据
     */
    suspend fun setItemFavoriteState(
        session: EmbySession,
        itemId: String,
        favorite: Boolean
    ): UserItemData

    /**
     * 获取播放信息（媒体源、转码配置等）
     *
     * @param session 会话信息
     * @param itemId 媒体项 ID
     * @param userId 用户 ID
     * @param mediaSourceId 媒体源 ID（可选，不指定时服务端自动选择）
     * @param audioStreamIndex 音频流索引（可选）
     * @param subtitleStreamIndex 字幕流索引（可选）
     * @param maxStreamingBitrate 最大流媒体比特率（可选）
     * @param deviceProfile 设备能力 Profile（由 S6 playback 层提供）
     * @param enableDirectPlay 是否启用直接播放（默认 true）
     * @param enableDirectStream 是否启用直接流（默认 true）
     * @param enableTranscoding 是否启用转码（默认 true）
     * @return 播放信息
     */
    suspend fun getPlaybackInfo(
        session: EmbySession,
        itemId: String,
        userId: String,
        mediaSourceId: String? = null,
        audioStreamIndex: Int? = null,
        subtitleStreamIndex: Int? = null,
        maxStreamingBitrate: Long? = null,
        deviceProfile: DeviceProfile? = null,
        enableDirectPlay: Boolean = true,
        enableDirectStream: Boolean = true,
        enableTranscoding: Boolean = true
    ): PlaybackInfo

    /**
     * 上报播放开始
     *
     * @param session 会话信息
     * @param report 播放上报数据
     */
    suspend fun reportPlaybackStarted(
        session: EmbySession,
        report: PlaybackReport
    )

    /**
     * 上报播放进度
     *
     * @param session 会话信息
     * @param report 播放上报数据
     */
    suspend fun reportPlaybackProgress(
        session: EmbySession,
        report: PlaybackReport
    )

    /**
     * 上报播放停止
     *
     * @param session 会话信息
     * @param report 播放上报数据
     */
    suspend fun reportPlaybackStopped(
        session: EmbySession,
        report: PlaybackReport
    )

    /**
     * 开始播放：获取播放信息、选择 MediaSource、构建 PlaybackSession。
     *
     * 这是 UI 层触发播放的统一入口，封装了 getPlaybackInfo + MediaSourceResolver。
     *
     * @param session Emby 会话信息
     * @param itemId 媒体项 ID
     * @param mediaSourceId 指定的媒体源 ID（可选）
     * @param audioIndex 音频流索引（可选）
     * @param subtitleIndex 字幕流索引（可选，-1 表示关闭字幕）
     * @return 完整的 PlaybackSession，用于构建 MediaItem 并传递给 PlaybackService
     */
    suspend fun startPlayback(
        session: EmbySession,
        itemId: String,
        mediaSourceId: String? = null,
        audioIndex: Int? = null,
        subtitleIndex: Int? = null
    ): PlaybackSession

    /**
     * 获取人员详情
     *
     * @param session 会话信息
     * @param personId 人员 ID
     * @return 人员详情
     */
    suspend fun getPersonDetail(
        session: EmbySession,
        personId: String,
    ): PersonDetail

    /**
     * 获取人员作品列表
     *
     * @param session 会话信息
     * @param personId 人员 ID
     * @param workType 作品类型（Movie、Series、Episode）
     * @param startIndex 起始索引，默认 0
     * @param limit 每页数量，默认 24
     * @return 分页的作品列表
     */
    suspend fun getPersonWorks(
        session: EmbySession,
        personId: String,
        workType: PersonWorkType,
        startIndex: Int = 0,
        limit: Int = 24,
    ): ItemsPage<BaseItem>
}
