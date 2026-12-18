/*
 * 创建时间：2026-06-21 12:00:00
 *
 * DTO → Domain 映射器：集中所有 DTO 到 Domain 的转换。
 *
 * 设计原则：
 * - 全部是扩展函数（Dto.toDomain()）
 * - nullable 安全转换，缺失字段填合理默认值
 * - 不依赖 Android 框架（纯 Kotlin）
 */

package com.vplay.android.data.emby

import com.vplay.android.data.emby.dto.AuthenticateByNameResultDto
import com.vplay.android.data.emby.dto.BaseItemDto
import com.vplay.android.data.emby.dto.ChapterInfoDto
import com.vplay.android.data.emby.dto.EmbyItemUserDataDto
import com.vplay.android.data.emby.dto.MediaSourceDto
import com.vplay.android.data.emby.dto.MediaStreamDto
import com.vplay.android.data.emby.dto.PersonDto
import com.vplay.android.data.emby.dto.PlaybackInfoResponseDto
import com.vplay.android.data.emby.dto.PlaybackProgressPayloadDto
import com.vplay.android.data.emby.dto.PlayMethodDto
import com.vplay.android.data.emby.dto.ViewDto
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.MediaSource
import com.vplay.android.domain.model.MediaStream
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.PersonDetail
import com.vplay.android.domain.model.PlaybackInfo
import com.vplay.android.domain.model.PlaybackReport
import com.vplay.android.domain.model.PlayMethod
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.domain.model.View

// region Authenticate DTO → Domain

fun AuthenticateByNameResultDto.toSession(
    serverUrl: String,
    fallbackUsername: String = "",
): EmbySession? {
    val accessToken = AccessToken ?: return null
    val userId = User?.Id ?: return null
    return EmbySession(
        serverUrl = serverUrl,
        accessToken = accessToken,
        userId = userId,
        username = User.Name ?: fallbackUsername,
    )
}

// endregion

// region PlaybackInfo DTO → Domain

fun PlaybackInfoResponseDto.toDomain(): PlaybackInfo = PlaybackInfo(
    mediaSources = MediaSources?.map { it.toDomain() } ?: emptyList(),
    playSessionId = PlaySessionId,
    errorCode = ErrorCode
)

fun MediaSourceDto.toDomain(): MediaSource = MediaSource(
    id = Id ?: "",
    name = Name ?: "",
    path = Path,
    directStreamUrl = DirectStreamUrl,
    transcodingUrl = TranscodingUrl,
    requiredHttpHeaders = RequiredHttpHeaders ?: emptyMap(),
    isRemote = IsRemote ?: false,
    container = Container,
    bitrate = Bitrate,
    size = Size,
    supportsDirectPlay = SupportsDirectPlay ?: false,
    supportsDirectStream = SupportsDirectStream ?: false,
    mediaStreams = MediaStreams?.map { it.toDomain() } ?: emptyList()
)

fun MediaStreamDto.toDomain(): MediaStream = MediaStream(
    index = Index ?: 0,
    type = Type,
    codec = Codec,
    language = Language,
    displayTitle = DisplayTitle,
    isDefault = IsDefault ?: false,
    isExternal = IsExternal ?: false,
    isTextSubtitleStream = IsTextSubtitleStream ?: false,
    supportsExternalStream = SupportsExternalStream ?: false,
    path = Path,
    width = Width,
    height = Height,
    averageFrameRate = AverageFrameRate,
    realFrameRate = RealFrameRate,
    bitRate = BitRate,
    channels = Channels,
    sampleRate = SampleRate,
    colorTransfer = ColorTransfer,
    colorPrimaries = ColorPrimaries,
    colorSpace = ColorSpace,
    videoRange = VideoRange,
    bitDepth = BitDepth,
    pixelFormat = PixelFormat,
    aspectRatio = AspectRatio,
)

// endregion

// region UserItemData DTO → Domain

fun EmbyItemUserDataDto.toDomain(): UserItemData = UserItemData(
    playbackPositionTicks = PlaybackPositionTicks ?: 0,
    playedPercentage = PlayedPercentage,
    played = Played ?: false,
    unplayedItemCount = UnplayedItemCount,
    playCount = PlayCount ?: 0,
    lastPlayedDate = LastPlayedDate,
    itemId = ItemId,
    isFavorite = IsFavorite ?: false
)

// endregion

// region Chapter DTO → Domain

fun ChapterInfoDto.toDomain(): Chapter = Chapter(
    startPositionTicks = StartPositionTicks ?: 0,
    name = Name,
    imageTag = ImageTag,
    chapterIndex = ChapterIndex ?: 0,
    markerType = MarkerType
)

fun List<ChapterInfoDto>?.toDomainChapters(): List<Chapter> =
    this?.map { it.toDomain() }
        ?.sortedWith(compareBy({ it.startPositionTicks }, { it.chapterIndex }))
        ?: emptyList()

// endregion

// region BaseItem DTO → Domain

fun BaseItemDto.toDomain(): BaseItem = BaseItem(
    id = Id ?: "",
    name = Name ?: "",
    type = Type,
    sortName = SortName ?: "",
    collectionType = CollectionType,
    dateCreated = DateCreated ?: "",
    dateLastSaved = DateLastSaved ?: "",
    seriesId = SeriesId,
    seriesPrimaryImageTag = SeriesPrimaryImageTag,
    seasonId = SeasonId,
    parentBackdropItemId = ParentBackdropItemId,
    parentLogoItemId = ParentLogoItemId,
    productionYear = ProductionYear,
    overview = Overview ?: "",
    communityRating = CommunityRating,
    officialRating = OfficialRating,
    imageTags = ImageTags ?: emptyMap(),
    backdropImageTags = BackdropImageTags ?: emptyList(),
    parentBackdropImageTags = ParentBackdropImageTags ?: emptyList(),
    parentLogoImageTag = ParentLogoImageTag,
    seriesName = SeriesName,
    parentIndexNumber = ParentIndexNumber,
    indexNumber = IndexNumber,
    runTimeTicks = RunTimeTicks,
    childCount = ChildCount,
    recursiveItemCount = RecursiveItemCount,
    seasonCount = SeasonCount,
    people = People?.map { it.toDomain() } ?: emptyList(),
    chapters = Chapters.toDomainChapters(),
    userData = UserData?.toDomain(),
    genres = Genres ?: emptyList(),
    studios = Studios?.mapNotNull { it.Name } ?: emptyList(),
    primaryImageAspectRatio = PrimaryImageAspectRatio,
)

/**
 * 将 BaseItemDto 映射为 PersonDetail
 *
 * 为什么单独一个 toPersonDetail 而不是复用 toDomain：
 * - PersonDetail 用于人员详情页，字段语义与 BaseItem 不同
 * - 避免 BaseItem 膨胀
 */
fun BaseItemDto.toPersonDetail(): PersonDetail = PersonDetail(
    id = Id ?: "",
    name = Name ?: "",
    type = Type,
    overview = Overview ?: "",
    productionYear = ProductionYear,
    premiereDate = PremiereDate,
    endDate = EndDate,
    productionLocations = ProductionLocations ?: emptyList(),
    imageTags = ImageTags ?: emptyMap(),
    primaryImageTag = PrimaryImageTag,
)


fun List<BaseItemDto>?.toDomainItems(): List<BaseItem> =
    this?.map { it.toDomain() } ?: emptyList()

// endregion

// region View DTO → Domain

fun ViewDto.toDomain(): View = View(
    id = Id ?: "",
    name = Name ?: "",
    collectionType = CollectionType,
    imageTags = ImageTags ?: emptyMap(),
    backdropImageTags = BackdropImageTags ?: emptyList(),
    primaryImageTag = PrimaryImageTag,
)

fun List<ViewDto>?.toDomainViews(): List<View> =
    this?.map { it.toDomain() } ?: emptyList()

// endregion

// region Person DTO → Domain

fun PersonDto.toDomain(): Person = Person(
    id = Id,
    name = Name ?: "",
    role = Role,
    type = Type,
    primaryImageTag = PrimaryImageTag
)

fun List<PersonDto>?.toDomainPeople(): List<Person> =
    this?.map { it.toDomain() } ?: emptyList()

// endregion

// region PlaybackReport Domain ↔ DTO

fun PlaybackReport.toDto(): PlaybackProgressPayloadDto = PlaybackProgressPayloadDto(
    ItemId = itemId,
    PositionTicks = positionTicks,
    IsPaused = isPaused,
    IsMuted = isMuted,
    EventName = eventName,
    CanSeek = canSeek,
    MediaSourceId = mediaSourceId,
    PlaySessionId = playSessionId,
    PlayMethod = playMethod?.toDto(),
    VolumeLevel = volumeLevel,
    PlaybackRate = playbackRate,
    QueueableMediaTypes = queueableMediaTypes.ifEmpty { null }
)

fun PlayMethod.toDto(): PlayMethodDto = when (this) {
    PlayMethod.Transcode -> PlayMethodDto.Transcode
    PlayMethod.DirectStream -> PlayMethodDto.DirectStream
    PlayMethod.DirectPlay -> PlayMethodDto.DirectPlay
}

// endregion

// region EmbyUrlBuilder 辅助转换

fun MediaSourceDto.toUrlBuilderData(): EmbyUrlBuilder.MediaSourceData =
    EmbyUrlBuilder.MediaSourceData(
        id = Id,
        directStreamUrl = DirectStreamUrl,
        transcodingUrl = TranscodingUrl
    )

// endregion
