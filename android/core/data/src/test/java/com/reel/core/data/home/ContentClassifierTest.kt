package com.reel.core.data.home

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.reel.core.database.ReelDatabase
import com.reel.core.model.*
import com.reel.core.source.adapter.SiteHomeResult
import com.reel.core.source.adapter.VodAdapter
import com.reel.core.source.aggregate.SourceAggregator
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ContentClassifierTest {

    private lateinit var db: ReelDatabase

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, ReelDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun categoryTable_coversAll13ContentKindsAndConfirmedDecisions() {
        // Eligible 5 kinds (including 量子/非凡 actual categories)
        listOf("电影片", "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "剧情片", "战争片", "Movie").forEach {
            assertEquals(it, ContentKind.MOVIE, ContentClassifier.classifyCategoryName(it))
        }
        listOf("连续剧", "国产剧", "香港剧", "韩国剧", "欧美剧", "台湾剧", "日本剧", "海外剧", "泰国剧", "TV").forEach {
            assertEquals(it, ContentKind.TV, ContentClassifier.classifyCategoryName(it))
        }
        listOf("动漫片", "国产动漫", "日韩动漫", "欧美动漫", "动画片", "少儿动漫", "Anime").forEach {
            assertEquals(it, ContentKind.ANIME, ContentClassifier.classifyCategoryName(it))
        }
        listOf("综艺片", "大陆综艺", "港台综艺", "日韩综艺", "欧美综艺", "Variety").forEach {
            assertEquals(it, ContentKind.VARIETY, ContentClassifier.classifyCategoryName(it))
        }
        listOf("纪录片", "记录片", "Documentary").forEach {
            assertEquals(it, ContentKind.DOCUMENTARY, ContentClassifier.classifyCategoryName(it))
        }

        // Excluded kinds & confirmed 5 edge cases
        listOf("短剧", "AI漫剧", "微短剧", "竖屏剧").forEach {
            assertEquals(it, ContentKind.SHORT_DRAMA, ContentClassifier.classifyCategoryName(it))
        }
        listOf("音乐", "KTV", "演唱会", "MV", "戏曲", "舞曲", "歌曲").forEach {
            assertEquals(it, ContentKind.MUSIC, ContentClassifier.classifyCategoryName(it))
        }
        listOf("体育", "足球", "篮球", "网球", "斯诺克", "WWE", "赛事").forEach {
            assertEquals(it, ContentKind.SPORTS, ContentClassifier.classifyCategoryName(it))
        }
        listOf("儿歌", "宝宝", "少儿启蒙", "儿童教学").forEach {
            assertEquals(it, ContentKind.KIDS, ContentClassifier.classifyCategoryName(it))
        }
        listOf("听书", "有声书", "相声", "评书", "电台", "广播").forEach {
            assertEquals(it, ContentKind.AUDIO, ContentClassifier.classifyCategoryName(it))
        }
        listOf("广场舞", "跳舞教学", "健身", "美食教程").forEach {
            assertEquals(it, ContentKind.LIFESTYLE, ContentClassifier.classifyCategoryName(it))
        }
        listOf("伦理片", "电影解说", "预告片", "新闻资讯", "小学课堂", "高中教育", "虎牙直播").forEach {
            assertEquals(it, ContentKind.OTHER_NON_VIDEO, ContentClassifier.classifyCategoryName(it))
        }
        assertEquals(ContentKind.UNKNOWN, ContentClassifier.classifyCategoryName("未知杂项"))
        assertEquals(ContentKind.UNKNOWN, ContentClassifier.classifyCategoryName(""))
    }

    @Test
    fun siteVerticalDerivation_preSkipsOnlyPureNonVideoAndNeverShortDramaOrAnime() {
        val musicSite = SiteConfig("MusicAiIKtv", "🎼KTV┃音乐🎼", 3, "csp_MusicAiIKtvGuard")
        val operaSite = SiteConfig("MusicAiLiYuan", "🎎戏曲┃秒播🎎", 3, "csp_MusicAiLiYuanGuard")
        val danceSite = SiteConfig("MusicAiTangDou", "💃跳舞┃教学💃", 3, "csp_MusicAiTangDouGuard")
        val sportSite = SiteConfig("SportAiWwe", "🌐WWE┃体育🌐", 3, "csp_SportAiWweGuard")
        val kidsSite = SiteConfig("ChildrenAiBaoBao", "👼宝宝┃儿歌👼", 3, "csp_ChildrenAiBaoBaoGuard")
        val bookSite = SiteConfig("BookHeMa", "🎃小马┃听书🎃", 3, "csp_BookHeMaGuard")
        val eduSite = SiteConfig("小学课堂", "📚小学┃课堂📚", 3, "csp_BiliGuard")
        val shortSite = SiteConfig("DuanJuAiHaoKan", "🍉短剧┃好看🍉", 3, "csp_DuanJuAiHaoKanGuard")
        val animeSite = SiteConfig("AnimeXiFan", "🤡稀饭┃动漫🤡", 3, "csp_AnimeXiFanGuard")
        val biliCollection = SiteConfig("bilibili", "🅱哔哩┃合集🅱", 3, "csp_BiliGuard")

        assertTrue(ContentClassifier.deriveSiteVertical(musicSite).shouldPreSkipInHomeAggregation)
        assertEquals(ContentKind.MUSIC, ContentClassifier.deriveSiteVertical(operaSite).verticalKind)
        assertTrue(ContentClassifier.deriveSiteVertical(operaSite).shouldPreSkipInHomeAggregation)
        assertEquals(ContentKind.LIFESTYLE, ContentClassifier.deriveSiteVertical(danceSite).verticalKind)
        assertTrue(ContentClassifier.deriveSiteVertical(danceSite).shouldPreSkipInHomeAggregation)
        assertTrue(ContentClassifier.deriveSiteVertical(sportSite).shouldPreSkipInHomeAggregation)
        assertTrue(ContentClassifier.deriveSiteVertical(kidsSite).shouldPreSkipInHomeAggregation)
        assertTrue(ContentClassifier.deriveSiteVertical(bookSite).shouldPreSkipInHomeAggregation)
        assertTrue(ContentClassifier.deriveSiteVertical(eduSite).shouldPreSkipInHomeAggregation)

        // Requirement #1: SHORT_DRAMA and ANIME must NEVER be pre-skipped!
        assertEquals(ContentKind.SHORT_DRAMA, ContentClassifier.deriveSiteVertical(shortSite).verticalKind)
        assertFalse(ContentClassifier.deriveSiteVertical(shortSite).shouldPreSkipInHomeAggregation)
        assertEquals(ContentKind.ANIME, ContentClassifier.deriveSiteVertical(animeSite).verticalKind)
        assertFalse(ContentClassifier.deriveSiteVertical(animeSite).shouldPreSkipInHomeAggregation)

        // Confirmed decision #5: 哔哩合集 -> UNKNOWN, relies only on item category or TMDB
        val biliProfile = ContentClassifier.deriveSiteVertical(biliCollection)
        assertEquals(ContentKind.UNKNOWN, biliProfile.verticalKind)
        assertFalse(biliProfile.shouldPreSkipInHomeAggregation)
    }

    @Test
    fun classifyFilm_enforcesPriorityAndConflictResolution() {
        val generalProfile = SiteVerticalProfile(ContentKind.UNKNOWN, isPureNonVideoVertical = false)
        val musicProfile = SiteVerticalProfile(ContentKind.MUSIC, isPureNonVideoVertical = true)

        // Priority 1: TMDB overrides everything
        val tmdbRes = ContentClassifier.classifyFilm(
            tmdbId = 12345,
            tmdbMediaKind = MediaKind.MOVIE,
            entries = listOf(EntryClassificationInput("m1", "音乐", musicProfile))
        )
        assertEquals(ContentKind.MOVIE, tmdbRes.kind)
        assertEquals(ContentKindSignal.TMDB, tmdbRes.signal)

        // Conflict resolution: general video site eligible entry beats non-video vertical entry
        val conflictWin = ContentClassifier.classifyFilm(
            tmdbId = null,
            tmdbMediaKind = null,
            entries = listOf(
                EntryClassificationInput("m1", "音乐", musicProfile),
                EntryClassificationInput("v1", "国产剧", generalProfile)
            )
        )
        assertEquals(ContentKind.TV, conflictWin.kind)
        assertEquals(ContentKindSignal.ITEM_CATEGORY, conflictWin.signal)

        // Conflict resolution: pure non-video vertical site CANNOT elevate a film into Hot List even if item says "电影"
        val cannotElevate = ContentClassifier.classifyFilm(
            tmdbId = null,
            tmdbMediaKind = null,
            entries = listOf(EntryClassificationInput("m1", "电影", musicProfile))
        )
        assertEquals(ContentKind.MUSIC, cannotElevate.kind)
        assertFalse(cannotElevate.kind.hotListEligible)

        // Priority 4: UNKNOWN fallback when no signals
        val unknownRes = ContentClassifier.classifyFilm(
            tmdbId = null,
            tmdbMediaKind = null,
            entries = listOf(EntryClassificationInput("v1", "", generalProfile))
        )
        assertEquals(ContentKind.UNKNOWN, unknownRes.kind)
        assertEquals(ContentKindSignal.UNKNOWN, unknownRes.signal)
        assertFalse(unknownRes.kind.hotListEligible)
    }

    @Test
    fun candidatePool_filtersNonVideoBeforeHealthCheckAndBackfillsWithVideo_andTmdbWritebackRecomputes() = runBlocking {
        val generalSite = SiteConfig("cms1", "综合影视站", 1, "https://example.com/vod")
        val mockAdapter = object : VodAdapter {
            override fun supports(site: SiteConfig) = true
            override suspend fun fetchHome(site: SiteConfig): SiteHomeResult {
                val nonVideo = (1..5).map { i ->
                    MediaItem(
                        id = "${site.key}:nv$i",
                        title = "广场舞教学$i",
                        year = 2025,
                        kind = MediaKind.MOVIE,
                        rawCategory = "广场舞",
                        sourceHits = 99999L, // Higher raw hits than video items!
                        routes = listOf(PlayRoute(site.key, site.name, "nv$i", "m3u8", routeType = RouteType.DIRECT))
                    )
                }
                val videos = (1..5).map { i ->
                    MediaItem(
                        id = "${site.key}:v$i",
                        title = "测试电影$i",
                        year = 2025,
                        kind = MediaKind.MOVIE,
                        rawCategory = "动作片",
                        sourceHits = 1000L,
                        routes = listOf(PlayRoute(site.key, site.name, "v$i", "m3u8", routeType = RouteType.DIRECT))
                    )
                }
                val unknownItem = MediaItem(
                    id = "${site.key}:u1",
                    title = "无分类大片",
                    year = 2025,
                    kind = MediaKind.MOVIE,
                    rawCategory = "",
                    sourceHits = 500L,
                    routes = listOf(PlayRoute(site.key, site.name, "u1", "m3u8", routeType = RouteType.DIRECT))
                )
                return SiteHomeResult(emptyList(), nonVideo + videos + unknownItem)
            }
            override suspend fun fetchCategory(site: SiteConfig, typeId: String, page: Int) = emptyList<MediaItem>()
            override suspend fun fetchDetail(site: SiteConfig, vodId: String): MediaItem? = null
            override suspend fun search(site: SiteConfig, keyword: String) = emptyList<MediaItem>()
        }

        val sourceAgg = SourceAggregator(listOf(mockAdapter), OkHttpClient())
        val homeAgg = HomeAggregator(sourceAgg, db.aggregatedHomeDao(), db.playabilityDao())
        homeAgg.aggregateFromSites(listOf(generalSite), pagesPerSite = 1)

        // All 11 items remain in DB (Red Line #1: never deleted)
        val allFilms = db.aggregatedHomeDao().getAllFilmsByHot(50)
        assertEquals(11, allFilms.size)

        // Candidate pool (limit=5) contains 0 non-video items and is backfilled with all 5 video items! (Red Line #2 & §6)
        val candidates = db.aggregatedHomeDao().getTopCandidatesByHot(5)
        assertEquals(5, candidates.size)
        assertTrue(candidates.all { it.contentKind == ContentKind.MOVIE.name })
        assertTrue(candidates.none { it.title.contains("广场舞") })

        // Requirement #2: TMDB enrichment write-back recomputes UNKNOWN -> MOVIE immediately
        val unknownEntity = allFilms.first { it.title == "无分类大片" }
        assertEquals(ContentKind.UNKNOWN.name, unknownEntity.contentKind)

        homeAgg.onTmdbEnriched(
            mergeKey = unknownEntity.mergeKey,
            enriched = MediaItem(
                id = unknownEntity.mergeKey,
                tmdbId = 999,
                title = "无分类大片",
                kind = MediaKind.MOVIE
            )
        )
        val updated = db.aggregatedHomeDao().getFilm(unknownEntity.mergeKey)!!
        assertEquals(ContentKind.MOVIE.name, updated.contentKind)
        assertEquals(ContentKindSignal.TMDB.name, updated.contentKindSignal)
    }

    @Test
    fun categoryMapper_preventsCrossChannelContamination() {
        // 1. Anime must NEVER leak into 国产电影 or 国产剧
        assertEquals("动漫", CategoryMapper.classify("动作片", "中国大陆", MediaKind.MOVIE, "开心锤锤世界").unifiedCategory)
        assertEquals("动漫", CategoryMapper.classify("国产剧", "中国大陆", MediaKind.SERIES, "火旺").unifiedCategory)

        // 2. Chinese drama with missing region must NEVER leak into 海外影视
        val yunChuLing = CategoryMapper.classify("电视剧", "", MediaKind.SERIES, "云初令")
        assertNotEquals("海外影视", yunChuLing.unifiedCategory)

        // 3. Explicit overseas item DOES enter 海外影视
        assertEquals("海外影视", CategoryMapper.classify("美剧", "美国", MediaKind.SERIES, "黑袍纠察队").unifiedCategory)

        // 4. 剧情片 / 喜剧片 are explicit movie categories (must NOT trigger generic "剧" -> SERIES)
        assertTrue(CategoryMapper.isExplicitMovieCategory("剧情片"))
        assertTrue(CategoryMapper.isExplicitMovieCategory("喜剧片"))
        assertFalse(CategoryMapper.isExplicitSeriesCategory("剧情片"))
        assertFalse(CategoryMapper.isExplicitSeriesCategory("喜剧片"))
        assertEquals("国产电影", CategoryMapper.classify("剧情片", "中国大陆", MediaKind.MOVIE, "什么意思夫妇").unifiedCategory)
        assertEquals("国产电影", CategoryMapper.classify("喜剧片", "中国大陆", MediaKind.MOVIE, "昏头转向").unifiedCategory)
    }
}
