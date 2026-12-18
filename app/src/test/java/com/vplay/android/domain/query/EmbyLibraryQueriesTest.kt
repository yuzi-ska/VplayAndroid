/*
 * 创建时间：2026-06-29 18:10:00
 *
 * EmbyLibraryQueries 测试：确认按 collectionType 规范化的查询参数与音乐库过滤。
 */

package com.vplay.android.domain.query

import com.vplay.android.domain.model.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmbyLibraryQueriesTest {

    @Test
    fun libraryItemsQuery_movies_usesMovieAndRecursiveTrue() {
        val query = libraryItemsQuery("movies", "view-m", 60)

        assertEquals("view-m", query["ParentId"])
        assertEquals(0, query["StartIndex"])
        assertEquals(60, query["Limit"])
        assertEquals(true, query["Recursive"])
        assertEquals("Movie", query["IncludeItemTypes"])
        assertEquals("SortName,ProductionYear", query["SortBy"])
        assertEquals("Ascending", query["SortOrder"])
    }

    @Test
    fun libraryItemsQuery_tvshows_usesSeries() {
        val query = libraryItemsQuery("tvshows", "view-s", 60)

        assertEquals("Series", query["IncludeItemTypes"])
        assertEquals("SortName", query["SortBy"])
        assertEquals(true, query["Recursive"])
    }

    @Test
    fun libraryItemsQuery_boxsets_usesBoxSet() {
        val query = libraryItemsQuery("boxsets", "view-b", 60)

        assertEquals("BoxSet", query["IncludeItemTypes"])
    }

    @Test
    fun libraryItemsQuery_mixedOrNull_omitsIncludeItemTypes() {
        val mixed = libraryItemsQuery(null, "view-x", 60)
        assertNull(mixed["IncludeItemTypes"])
        assertEquals("IsFolder,SortName", mixed["SortBy"])

        val unknown = libraryItemsQuery("unknownType", "view-x", 60)
        assertNull(unknown["IncludeItemTypes"])
    }

    @Test
    fun libraryItemsQuery_commonFieldsPresent() {
        val query = libraryItemsQuery("movies", "view-m", 60)

        assertEquals(
            "PrimaryImageAspectRatio,ImageTags,SortName,DateCreated,UserData,ProductionYear",
            query["Fields"],
        )
        assertEquals("Primary,Backdrop,Thumb", query["EnableImageTypes"])
        assertEquals(true, query["EnableUserData"])
    }

    @Test
    fun libraryItemsQuery_recentSort_overridesDefaultSort() {
        val query = libraryItemsQuery(
            collectionType = "tvshows",
            parentId = "view-s",
            limit = 30,
            sortBy = "DateCreated",
            sortOrder = "Descending",
        )

        assertEquals("DateCreated", query["SortBy"])
        assertEquals("Descending", query["SortOrder"])
    }

    @Test
    fun libraryItemsQuery_withStartIndex_setsPagingOffset() {
        val query = libraryItemsQuery("movies", "view-m", 30, startIndex = 30)

        assertEquals(30, query["Limit"])
        assertEquals(30, query["StartIndex"])
    }

    @Test
    fun libraryLatestQuery_videoLibraries_useMediaTypesVideo() {
        assertEquals("Video", libraryLatestQuery("movies", "v", 8)["MediaTypes"])
        assertEquals("Video", libraryLatestQuery("tvshows", "v", 8)["MediaTypes"])
        // 视频库不带 IncludeItemTypes，让 Emby 按库返回最新添加项
        assertNull(libraryLatestQuery("tvshows", "v", 8)["IncludeItemTypes"])
    }

    @Test
    fun libraryLatestQuery_boxsets_usesIncludeItemTypesWithoutMediaTypes() {
        val query = libraryLatestQuery("boxsets", "v", 8)

        assertEquals("BoxSet", query["IncludeItemTypes"])
        assertNull(query["MediaTypes"])
    }

    @Test
    fun libraryLatestQuery_mixedOrNull_omitsBothMediaTypesAndIncludeItemTypes() {
        val query = libraryLatestQuery(null, "v", 8)

        assertNull(query["MediaTypes"])
        assertNull(query["IncludeItemTypes"])
        assertEquals("v", query["ParentId"])
        assertEquals(true, query["Recursive"])
    }

    @Test
    fun libraryItemsByIdsQuery_joinsIdsWithCommaAndDropsServerSorting() {
        val query = libraryItemsByIdsQuery(
            collectionType = "movies",
            parentId = "view-m",
            ids = listOf("a1", "b2", "c3"),
        )

        assertEquals("a1,b2,c3", query["Ids"])
        assertEquals(3, query["Limit"])
        assertNull(query["SortBy"])
        assertNull(query["SortOrder"])
    }

    @Test
    fun libraryItemsByIdsQuery_emptyIds_omitsIds() {
        val query = libraryItemsByIdsQuery(
            collectionType = "movies",
            parentId = "view-m",
            ids = emptyList(),
        )

        assertEquals("", query["Ids"])
        assertEquals(0, query["Limit"])
    }

    @Test
    fun libraryRandomIndexQuery_dropsImagesAndUserData_keepsCollectionTypeDefaults() {
        val query = libraryRandomIndexQuery(
            collectionType = "movies",
            parentId = "view-m",
            limit = 500,
            startIndex = 500,
        )

        assertEquals(false, query["EnableImages"])
        assertEquals(false, query["EnableUserData"])
        assertEquals("SortName", query["Fields"])
        assertEquals(500, query["Limit"])
        assertEquals(500, query["StartIndex"])
        assertEquals("Movie", query["IncludeItemTypes"])
        assertEquals("SortName,ProductionYear", query["SortBy"])
    }

    @Test
    fun resumeItemsQuery_withoutParentId_requestsSeriesArtworkAndSeason() {
        val query = resumeItemsQuery()

        // 首页全选继续观看走的就是这一份：参数必须与历史请求逐字一致
        assertEquals(20, query["Limit"])
        assertEquals(true, query["Recursive"])
        assertEquals("Video", query["MediaTypes"])
        assertEquals("Movie,Episode", query["IncludeItemTypes"])
        assertEquals(true, query["EnableUserData"])
        assertEquals(true, query["EnableImages"])
        assertEquals("Primary,Backdrop,Thumb", query["EnableImageTypes"])
        assertEquals(1, query["ImageTypeLimit"])
        assertEquals(
            "Overview,RunTimeTicks,ProductionYear,UserData,SeriesId,SeasonId,SeriesName,SeriesPrimaryImageTag,ParentIndexNumber," +
                "IndexNumber,DateCreated,ImageTags,BackdropImageTags,ParentBackdropImageTags,ParentBackdropItemId",
            query["Fields"],
        )
        assertNull(query["ParentId"])
    }

    @Test
    fun resumeItemsQuery_withParentId_addsOnlyParentId() {
        val query = resumeItemsQuery(parentId = "view-m")

        assertEquals("view-m", query["ParentId"])
        // 除 ParentId 外与无筛选版本完全一致，避免按库时悄悄改变其它参数
        assertEquals(resumeItemsQuery() + ("ParentId" to "view-m"), query)
    }

    @Test
    fun libraryRandomIndexQuery_tvshows_keepsSeriesFilter() {
        val query = libraryRandomIndexQuery(
            collectionType = "tvshows",
            parentId = "view-s",
            limit = 500,
        )

        assertEquals("Series", query["IncludeItemTypes"])
        assertEquals(false, query["EnableImages"])
    }

    @Test
    fun filterDisplayableLibraries_keepsOnlyMoviesAndTvShows() {
        val views = listOf(
            View(id = "m", name = "电影", collectionType = "movies"),
            View(id = "mu", name = "音乐", collectionType = "music"),
            View(id = "tv", name = "剧集", collectionType = "tvshows"),
            View(id = "ph", name = "Photos", collectionType = "photos"),
            View(id = "hv", name = "Home Videos", collectionType = "homevideos"),
            View(id = "bk", name = "Books", collectionType = "books"),
            View(id = "ab", name = "Audiobooks", collectionType = "audiobooks"),
            View(id = "bx", name = "Boxsets", collectionType = "boxsets"),
            View(id = "pl", name = "Playlists", collectionType = "playlists"),
            View(id = "x", name = "混合", collectionType = null),
        )

        val result = views.filterDisplayableLibraries()

        assertEquals(listOf("m", "tv"), result.map { it.id })
    }
}
