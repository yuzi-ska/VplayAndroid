/*
 * 创建时间：2026-06-29 18:10:00
 *
 * 媒体库查询策略：按 collectionType 规范化 Emby/Jellyfin 的 Items / Latest 查询参数。
 *
 * 为什么按 collectionType 分支：
 * 早期写死 IncludeItemTypes=Movie,Series + Recursive=false，对非电影/剧集库返回空，
 * 对电影/剧集库返回 CollectionFolder 文件夹节点（无海报）。对齐 jellyfin-web 的
 * movies.js / tvshows.js 等做法，用 Recursive=true + 对应 IncludeItemTypes，
 * 让服务器返回真实内容项（Movie/Series/BoxSet 等，均有 Primary 海报）。
 */

package com.vplay.android.domain.query

import com.vplay.android.domain.model.View
import com.vplay.android.domain.search.LibrarySearchItemType
import com.vplay.android.domain.search.DEFAULT_LIBRARY_SEARCH_ITEM_TYPES
import com.vplay.android.domain.search.SEARCH_REMOTE_RESULT_LIMIT
import com.vplay.android.domain.search.normalizeSearchText

// 二级界面 getUserItems 公共字段：所有库类型共享
// ProductionYear 供媒体库海报副标题显示年份
private const val ITEMS_FIELDS = "PrimaryImageAspectRatio,ImageTags,SortName,DateCreated,UserData,ProductionYear"
private const val ITEMS_ENABLE_IMAGE_TYPES = "Primary,Backdrop,Thumb"
private const val LATEST_FIELDS = "PrimaryImageAspectRatio,ImageTags,SortName,UserData,ProductionYear"

// 搜索 Fields 对齐桌面 LIBRARY_SEARCH_FIELDS：打分依赖 People/Overview/SortName/SeriesName
private const val SEARCH_FIELDS = "Overview,People,Genres,Studios,SortName,DateLastSaved,RunTimeTicks,SeriesId,SeasonId,SeriesName,ParentIndexNumber,IndexNumber," +
    "ProductionYear,UserData,ImageTags,BackdropImageTags,ParentBackdropImageTags,ParentBackdropItemId," +
    "ParentLogoItemId,ParentLogoImageTag"

/**
 * 二级界面 getUserItems 查询：按媒体库 collectionType 规范化参数。
 *
 * 视频库用 Recursive=true + IncludeItemTypes 精准命中内容项；
 * mixed/未知库不设 IncludeItemTypes，让服务器按库检测类型返回全部内容。
 */
fun libraryItemsQuery(
    collectionType: String?,
    parentId: String,
    limit: Int,
    startIndex: Int = 0,
    sortBy: String? = null,
    sortOrder: String? = null,
): Map<String, Any?> {
    val base = mutableMapOf<String, Any?>(
        "ParentId" to parentId,
        "StartIndex" to startIndex,
        "Limit" to limit,
        "Recursive" to true,
        "Fields" to ITEMS_FIELDS,
        "EnableImageTypes" to ITEMS_ENABLE_IMAGE_TYPES,
        "EnableUserData" to true,
        "SortOrder" to (sortOrder ?: "Ascending"),
    )
    when (collectionType) {
        "movies" -> {
            base["IncludeItemTypes"] = "Movie"
            base["SortBy"] = "SortName,ProductionYear"
        }
        "tvshows" -> {
            base["IncludeItemTypes"] = "Series"
            base["SortBy"] = "SortName"
        }
        // 当前入口只开放 movies/tvshows；这些类型的查询分支保留给后续逐步支持，不从媒体库根页暴露。
        "boxsets" -> {
            base["IncludeItemTypes"] = "BoxSet"
            base["SortBy"] = "SortName"
        }
        "musicvideos" -> {
            base["IncludeItemTypes"] = "MusicVideo"
            base["SortBy"] = "SortName"
        }
        "homevideos" -> {
            base["IncludeItemTypes"] = "Video,Photo"
            base["SortBy"] = "SortName"
        }
        "photos" -> {
            base["IncludeItemTypes"] = "Photo"
            base["SortBy"] = "SortName"
        }
        "books" -> {
            base["IncludeItemTypes"] = "Book"
            base["SortBy"] = "ProductionYear,SortName"
        }
        "playlists" -> {
            base["IncludeItemTypes"] = "Playlist"
            base["SortBy"] = "SortName"
        }
        // mixed / 未知 / null：不设 IncludeItemTypes，返回库内全部内容；文件夹置顶再按名排序
        else -> {
            base["SortBy"] = "IsFolder,SortName"
        }
    }
    sortBy?.let { base["SortBy"] = it }
    return base
}

/**
 * 首页每库 getLatestItems 查询：按 collectionType 选 MediaTypes 或 IncludeItemTypes。
 *
 * 视频库用 MediaTypes=Video 让 Emby 按库返回最新视频；
 * 容器/非视频库（boxsets/photos/books/playlists）用 IncludeItemTypes 精准命中，
 * 不传 MediaTypes（BoxSet/Photo 等非 Video，传 MediaTypes=Video 会返回空）。
 */
fun libraryLatestQuery(collectionType: String?, parentId: String, limit: Int): Map<String, Any?> {
    val base = mutableMapOf<String, Any?>(
        "ParentId" to parentId,
        "Limit" to limit,
        "Recursive" to true,
        "EnableUserData" to true,
        "Fields" to LATEST_FIELDS,
    )
    when (collectionType) {
        "movies", "tvshows", "musicvideos", "homevideos" -> {
            base["MediaTypes"] = "Video"
        }
        "boxsets" -> {
            base["IncludeItemTypes"] = "BoxSet"
        }
        "photos" -> {
            base["IncludeItemTypes"] = "Photo"
        }
        "books" -> {
            base["IncludeItemTypes"] = "Book"
        }
        "playlists" -> {
            base["IncludeItemTypes"] = "Playlist"
        }
        // mixed / 未知 / null：不限定类型，Emby 按库返回最新添加项
        else -> Unit
    }
    return base
}

/**
 * 首页继续观看查询。parentId 非空 = 只取该媒体库（Recursive 含库内剧集）的续看条目；
 * 首页限定来源时仅追加 ParentId。
 */
fun resumeItemsQuery(parentId: String? = null): Map<String, Any?> = buildMap<String, Any?> {
    put("Limit", 20)
    put("Recursive", true)
    put("MediaTypes", "Video")
    put("IncludeItemTypes", "Movie,Episode")
    put("EnableUserData", true)
    put("EnableImages", true)
    put("EnableImageTypes", "Primary,Backdrop,Thumb")
    put("ImageTypeLimit", 1)
    put(
        "Fields",
        "Overview,RunTimeTicks,ProductionYear,UserData,SeriesId,SeasonId,SeriesName,SeriesPrimaryImageTag,ParentIndexNumber," +
            "IndexNumber,DateCreated,ImageTags,BackdropImageTags,ParentBackdropImageTags,ParentBackdropItemId",
    )
    if (parentId != null) put("ParentId", parentId)
}

/**
 * 媒体库搜索查询：SearchTerm 全库递归搜索，参数对齐桌面 buildEmbyLibrarySearchQuery。
 * 搜索词在此归一化，调用方不需要预处理；类型范围映射 IncludeItemTypes。
 */
fun librarySearchQuery(
    searchTerm: String,
    itemTypes: List<LibrarySearchItemType> = DEFAULT_LIBRARY_SEARCH_ITEM_TYPES,
    limit: Int = SEARCH_REMOTE_RESULT_LIMIT,
    startIndex: Int = 0,
): Map<String, Any?> = mapOf(
    "SearchTerm" to normalizeSearchText(searchTerm),
    "Recursive" to true,
    "IncludeItemTypes" to itemTypes.joinToString(",") { it.name },
    "Fields" to SEARCH_FIELDS,
    "EnableUserData" to true,
    "Limit" to limit,
    "StartIndex" to startIndex,
)

/**
 * 随机排序/随机播放的候选索引查询：按确定性排序分页拉取全量轻量 ID。
 *
 * 为什么不用服务端 SortBy=Random 一次拉全量：Emby/Jellyfin 的 Random 排序在每次请求
 * 都重新随机（Jellyfin RandomComparer 每次比较生成新 GUID），无固定种子可复现。
 * 本查询保持 libraryItemsQuery 的 collectionType 分支与确定性排序，只把返回裁剪到
 * 索引必需字段，配合 EnableImages=false / EnableUserData=false 降低全量分页的传输成本。
 */
fun libraryRandomIndexQuery(
    collectionType: String?,
    parentId: String,
    limit: Int,
    startIndex: Int = 0,
): Map<String, Any?> {
    val base = libraryItemsQuery(
        collectionType = collectionType,
        parentId = parentId,
        limit = limit,
        startIndex = startIndex,
    ).toMutableMap()
    base["Fields"] = "SortName"
    base["EnableImages"] = false
    base["EnableUserData"] = false
    return base
}

/**
 * 随机播放队列的可播单元索引查询：Recursive 拉全库 Movie + Episode。
 *
 * 剧集库的展示单元是 Series，但 Series 不是可播放实体——直接进队会让服务端
 * `Items/{id}/PlaybackInfo` 返回 500（Unable to cast 'Series' to 'IHasMediaSources'，
 * 2026-10-06 实证）。因此队列候选必须与随机排序的展示候选（libraryRandomIndexQuery）
 * 分开查询：本查询把剧集库展开为全部单集，电影库自然只回电影。
 * 与随机索引一致：确定性排序保证分页稳定，轻量字段降低传输成本。
 */
fun libraryPlayableIndexQuery(
    parentId: String,
    limit: Int,
    startIndex: Int = 0,
): Map<String, Any?> = mapOf(
    "ParentId" to parentId,
    "StartIndex" to startIndex,
    "Limit" to limit,
    "Recursive" to true,
    "IncludeItemTypes" to "Movie,Episode",
    "SortBy" to "SortName",
    "SortOrder" to "Ascending",
    "Fields" to "SortName",
    "EnableImages" to false,
    "EnableUserData" to false,
)

/**
 * 随机排列分页回查：按 Ids 一次拉取当前页的完整对象。
 *
 * Emby 文档明确 Ids 支持 "This allows multiple, comma delimited"（与官方客户端
 * getItems.ts 的 Ids 逗号分隔一致）。服务端按 Ids 返回的顺序不保证等于请求顺序，
 * 展示顺序由调用方按本地排列切片重新摆放，因此显式清掉服务端排序参数。
 */
fun libraryItemsByIdsQuery(
    collectionType: String?,
    parentId: String,
    ids: List<String>,
): Map<String, Any?> {
    val base = libraryItemsQuery(
        collectionType = collectionType,
        parentId = parentId,
        limit = ids.size,
    ).toMutableMap()
    base.remove("SortBy")
    base.remove("SortOrder")
    base["Ids"] = ids.joinToString(",")
    return base
}

/**
 * 只展示电影和剧集库：账号拥有音乐、图片、家庭视频、有声书等库时，源头隐藏可避免下游 Similar/PlaybackInfo 误进非影视链路。
 */
fun List<View>.filterDisplayableLibraries(): List<View> =
    filter { it.collectionType == "movies" || it.collectionType == "tvshows" }
