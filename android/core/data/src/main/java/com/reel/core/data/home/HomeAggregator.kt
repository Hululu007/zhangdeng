package com.reel.core.data.home

import com.reel.core.database.dao.AggregatedHomeDao
import com.reel.core.database.dao.PlayabilityDao
import com.reel.core.database.entity.AggregatedFilmEntity
import com.reel.core.database.entity.PlayabilityRecordEntity
import com.reel.core.database.entity.RouteEntryEntity
import com.reel.core.database.entity.SourceEntryEntity
import com.reel.core.model.MediaItem
import com.reel.core.model.PlayabilityStatus
import com.reel.core.model.RouteType
import com.reel.core.model.SiteConfig
import com.reel.core.source.aggregate.SourceAggregator
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ln

data class AggregationSummary(
    val totalSites: Int,
    val succeededSites: Int,
    val failedSiteKeys: List<String>,
    val totalSourceEntries: Int,
    val mergedFilmCount: Int
)

/**
 * Cross-source Home content aggregator (Appendix §2):
 * - Single-source isolation: failing/slow sites are skipped and retain their cached Room entries.
 * - Cross-source merge via MergeKeyBuilder (reusing :core:metadata TitleCleaner).
 * - Hot score combines normalized per-site hits + cross-source appearance weight.
 */
@Singleton
class HomeAggregator @Inject constructor(
    private val sourceAggregator: SourceAggregator,
    private val homeDao: AggregatedHomeDao,
    private val playabilityDao: PlayabilityDao
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    // Cross-refresh rotation tracker: ensures tail sites in large (95-site) configs never starve under the 12s cap.
    private val lastScannedAtBySite = ConcurrentHashMap<String, Long>()
    // Derived site vertical cache (computed from site categories + meta; never hardcoded site list).
    private val siteProfiles = ConcurrentHashMap<String, SiteVerticalProfile>()
    // Measured EMA latency (ms) & consecutive failure streak so fastest reliable sites are always scheduled first.
    private val siteLatencyMs = ConcurrentHashMap<String, Long>()
    private val siteFailStreak = ConcurrentHashMap<String, Int>()
    private val rebuildMutex = Mutex()

    fun resetRotation() {
        lastScannedAtBySite.clear()
        siteProfiles.clear()
        siteLatencyMs.clear()
        siteFailStreak.clear()
    }

    suspend fun aggregateFromSites(
        sites: List<SiteConfig>,
        perSiteTimeoutMs: Long = 8_000L,
        pagesPerSite: Int = 2,
        overallTimeoutMs: Long = 12_000L,
        maxItemsPerSite: Int = 30,
        maxCategoriesPerSite: Int = 3,
        categoryNameFilter: ((String) -> Boolean)? = null,
        maxConcurrency: Int = 12,
        firstBatchSiteCount: Int = 0,
        onFirstBatchFlushed: (() -> Unit)? = null
    ): AggregationSummary = coroutineScope {
        val jarLoader = sourceAggregator.jarSpiderLoader()
        val supported = sites
            .filter { site ->
                if (!site.isSupportedInM2() || sourceAggregator.adapterFor(site) == null) return@filter false
                if (isCloudOrMetaSite(site)) return@filter false
                if (CategoryMapper.isHongGuoSite(site.key, site.name, site.api)) return@filter false
                if (site.type == 3 && jarLoader?.isSiteInCooldown(site.key) == true) return@filter false
                val profile = siteProfiles.computeIfAbsent(site.key) { ContentClassifier.deriveSiteVertical(site) }
                // Pre-skip pure non-video vertical sites (MUSIC/SPORTS/KIDS/AUDIO/LIFESTYLE/LIVE/EDU/TOOL)
                // NEVER pre-skip SHORT_DRAMA or ANIME vertical sites!
                !profile.shouldPreSkipInHomeAggregation
            }
            .sortedWith(
                compareBy<SiteConfig> { (siteFailStreak[it.key] ?: 0).coerceAtMost(3) }
                    .thenBy { sitePriorityTier(it) }
                    .thenBy { siteLatencyMs[it.key] ?: 1_500L }
                    .thenBy { lastScannedAtBySite[it.key] ?: 0L }
            )
        val semaphore = Semaphore(maxConcurrency.coerceIn(4, 16))
        val failedKeys = java.util.Collections.synchronizedList(mutableListOf<String>())
        val succeededCounter = AtomicInteger(0)
        val firstBatchSignaled = AtomicBoolean(false)
        val aggDeadline = if (overallTimeoutMs > 0L) System.currentTimeMillis() + overallTimeoutMs else Long.MAX_VALUE

        val results = supported.map { site ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    if (System.currentTimeMillis() >= aggDeadline) {
                        return@withPermit site to null
                    }
                    val startedAt = System.currentTimeMillis()
                    lastScannedAtBySite[site.key] = startedAt
                    val siteBudget = (aggDeadline - startedAt).coerceIn(1_000L, perSiteTimeoutMs)
                    val items = withTimeoutOrNull(siteBudget) {
                        runCatching {
                            val adapter = sourceAggregator.adapterFor(site)!!
                            val home = adapter.fetchHome(site)
                            if (home.categories.isNotEmpty()) {
                                siteProfiles[site.key] = ContentClassifier.deriveSiteVertical(site, home.categories)
                            }
                            val collected = linkedMapOf<String, MediaItem>()
                            if (categoryNameFilter == null) {
                                home.items
                                    .filterNot { CategoryMapper.isRankListPlaceholderTitle(it.title) }
                                    .forEach { collected[it.id] = it }
                            }
                            // Pull top categories concurrently (instead of sequentially) when pagesPerSite > 1
                            if (pagesPerSite > 1 && home.categories.isNotEmpty() && collected.size < maxItemsPerSite) {
                                val pageLimit = (pagesPerSite - 1).coerceIn(1, 2)
                                val targetCats = if (categoryNameFilter != null) {
                                    home.categories.filter { categoryNameFilter(it.name) }
                                } else {
                                    home.categories
                                }.take(maxCategoriesPerSite)
                                val catBatches = coroutineScope {
                                    targetCats.map { cat ->
                                        async(Dispatchers.IO) {
                                            val list = mutableListOf<MediaItem>()
                                            for (page in 1..pageLimit) {
                                                runCatching { adapter.fetchCategory(site, cat.id, page) }
                                                    .getOrDefault(emptyList())
                                                    .filterNot { CategoryMapper.isRankListPlaceholderTitle(it.title) }
                                                    .forEach { item ->
                                                        list += if (item.rawCategory.isBlank()) item.copy(rawCategory = cat.name) else item
                                                    }
                                            }
                                            list
                                        }
                                    }.awaitAll()
                                }
                                for (batch in catBatches) {
                                    for (item in batch) {
                                        if (collected.size >= maxItemsPerSite) break
                                        collected.putIfAbsent(item.id, item)
                                    }
                                    if (collected.size >= maxItemsPerSite) break
                                }
                            }
                            collected.values.take(maxItemsPerSite)
                        }.getOrNull()
                    }
                    val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(50L)
                    if (items == null) {
                        failedKeys += site.key
                        siteFailStreak.compute(site.key) { _, prev -> ((prev ?: 0) + 1).coerceAtMost(5) }
                        siteLatencyMs[site.key] = ((siteLatencyMs[site.key] ?: 2_000L) + 2_500L).coerceAtMost(10_000L)
                        return@withPermit site to null
                    }
                    siteFailStreak[site.key] = 0
                    siteLatencyMs.compute(site.key) { _, prev ->
                        if (prev == null) elapsed else (prev * 2 + elapsed) / 3
                    }
                    // Stream each site's results directly into Room as soon as it returns!
                    persistSiteItems(site, items, System.currentTimeMillis())
                    val okCount = succeededCounter.incrementAndGet()
                    if (firstBatchSiteCount > 0 &&
                        okCount >= firstBatchSiteCount &&
                        firstBatchSignaled.compareAndSet(false, true)
                    ) {
                        rebuildMutex.withLock { rebuildAggregatedFilmsFromCache(System.currentTimeMillis()) }
                        onFirstBatchFlushed?.invoke()
                    }
                    site to items
                }
            }
        }.awaitAll()

        val now = System.currentTimeMillis()
        val succeeded = succeededCounter.get()
        val mergedCount = rebuildMutex.withLock { rebuildAggregatedFilmsFromCache(now) }
        if (firstBatchSiteCount > 0 && firstBatchSignaled.compareAndSet(false, true)) {
            onFirstBatchFlushed?.invoke()
        }
        val totalEntries = homeDao.getAllSourceEntries().size
        AggregationSummary(
            totalSites = supported.size,
            succeededSites = succeeded,
            failedSiteKeys = failedKeys.toList(),
            totalSourceEntries = totalEntries,
            mergedFilmCount = mergedCount
        )
    }

    private suspend fun persistSiteItems(site: SiteConfig, items: List<MediaItem>, now: Long) {
        val sourceEntities = mutableListOf<SourceEntryEntity>()
        val routeEntities = mutableListOf<RouteEntryEntity>()
        for (item in items) {
            val nonCloudRoutes = item.routes.filterNot { com.reel.core.source.adapter.CloudDriveClassifier.isCloudRoute(it) }
            if (item.routes.isNotEmpty() && nonCloudRoutes.isEmpty()) continue
            val vodId = item.id.substringAfter(':', item.id)
            val keyRes = MergeKeyBuilder.build(item.title, item.year, item.kind, site.key, vodId)
            sourceEntities += SourceEntryEntity(
                mergeKey = keyRes.mergeKey,
                siteKey = site.key,
                siteName = site.name,
                vodId = vodId,
                rawTitle = item.title,
                rawPosterUrl = item.posterUrl,
                posterReferer = item.posterReferer,
                sourceHits = item.sourceHits,
                remarks = item.remarks,
                rawCategory = item.rawCategory,
                region = item.region,
                year = keyRes.effectiveYear,
                updatedAt = now
            )
            nonCloudRoutes.forEachIndexed { idx, r ->
                routeEntities += RouteEntryEntity(
                    mergeKey = keyRes.mergeKey,
                    siteKey = site.key,
                    siteName = r.siteName,
                    vodId = r.vodId,
                    routeIndex = idx,
                    flag = r.flag,
                    routeType = r.routeType.name,
                    cloudProvider = r.cloudProvider,
                    cloudDisplayName = r.cloudDisplayName,
                    sampleUrl = r.episodes.firstOrNull()?.playUrl.orEmpty(),
                    episodesJson = json.encodeToString(r.episodes),
                    shareAlive = r.shareAlive,
                    updatedAt = now
                )
            }
        }
        if (sourceEntities.isNotEmpty()) homeDao.upsertSourceEntries(sourceEntities)
        if (routeEntities.isNotEmpty()) homeDao.upsertRoutes(routeEntities)
    }

    /**
     * Rebuilds `aggregated_films` from all cached `source_entries`, `route_entries`, and `playability_records`.
     * Computes hotScore = normalizedHits * crossSourceMultiplier, and rankScore = hotScore * playConfidence.
     */
    suspend fun rebuildAggregatedFilmsFromCache(now: Long = System.currentTimeMillis()): Int {
        val allEntries = homeDao.getAllSourceEntries().filterNot { e ->
            com.reel.core.source.adapter.CloudDriveClassifier.isCloudOrMetaSiteText("${e.siteKey} ${e.siteName}") ||
                CategoryMapper.isHongGuoSite(e.siteKey, e.siteName)
        }
        if (allEntries.isEmpty()) return 0

        // Per-site max hits for normalization
        val maxHitsBySite = allEntries.groupBy { it.siteKey }
            .mapValues { (_, list) -> list.maxOfOrNull { it.sourceHits }?.coerceAtLeast(1L) ?: 1L }

        val playabilityByFilm = playabilityDao.getAll().groupBy { it.mergeKey }
        val grouped = allEntries.groupBy { it.mergeKey }

        // Cross-mergeKey short-drama index: if ANY source entry for a normalized title is a short drama
        // (e.g. 量子 `短剧`/`AI漫剧` or a short-drama site), force ALL mergeKeys for that title (even `|MOVIE`
        // from a mislabeled Type 3 site) into SHORT_DRAMA so it never leaks into 片库/国产电影.
        val knownShortDramaTitles = allEntries
            .filter { e ->
                CategoryMapper.isShortDramaSite(e.siteKey, e.siteName) ||
                    CategoryMapper.isLikelyShortDrama(e.rawCategory, e.rawTitle, e.remarks)
            }
            .map { e -> sourceAggregator.normalizeKey(e.rawTitle) }
            .filter { it.isNotBlank() }
            .toSet()

        val films = mutableListOf<AggregatedFilmEntity>()

        for ((mergeKey, rawEntries) in grouped) {
            val entries = rawEntries.sortedWith(compareBy<SourceEntryEntity> { it.siteKey }.thenBy { it.vodId })
            val primary = entries.first()
            val allRawCategories = entries.map { it.rawCategory }.filter { it.isNotBlank() }.distinct().joinToString(" ")
            val allRegions = entries.map { it.region }.filter { it.isNotBlank() }.distinct().joinToString(" ")
            val allRemarks = entries.map { it.remarks }.filter { it.isNotBlank() }.distinct().joinToString(" ")

            val routes = homeDao.getRoutesForFilm(mergeKey)
            val maxEpCount = routes.maxOfOrNull { r ->
                runCatching { json.decodeFromString<List<com.reel.core.model.Episode>>(r.episodesJson).size }.getOrDefault(0)
            } ?: 0

            val existing = homeDao.getFilm(mergeKey)
            val classificationInputs = entries.map { e ->
                val profile = siteProfiles[e.siteKey] ?: ContentClassifier.deriveSiteVertical(
                    SiteConfig(key = e.siteKey, name = e.siteName, type = 1, api = "")
                )
                EntryClassificationInput(e.siteKey, e.rawCategory, profile)
            }
            val existingMediaKind = existing?.kind?.let {
                runCatching { com.reel.core.model.MediaKind.valueOf(it) }.getOrNull()
            }
            val contentClass = ContentClassifier.classifyFilm(
                tmdbId = existing?.tmdbId,
                tmdbMediaKind = existingMediaKind,
                entries = classificationInputs
            )
            val anyEntryAnime = entries.any { e ->
                CategoryMapper.isAnimeOrDonghua(e.rawCategory, e.rawTitle) ||
                    siteProfiles[e.siteKey]?.verticalKind == com.reel.core.model.ContentKind.ANIME
            }
            val inferredKind = inferKind(allRawCategories.ifBlank { primary.rawCategory }, allRemarks.ifBlank { primary.remarks }, maxEpCount)
            val kind = when {
                existing?.tmdbId != null && existingMediaKind != null -> existingMediaKind
                anyEntryAnime || contentClass.kind == com.reel.core.model.ContentKind.ANIME -> com.reel.core.model.MediaKind.ANIME
                contentClass.kind == com.reel.core.model.ContentKind.VARIETY -> com.reel.core.model.MediaKind.VARIETY
                contentClass.kind == com.reel.core.model.ContentKind.DOCUMENTARY -> com.reel.core.model.MediaKind.DOCUMENTARY
                contentClass.kind == com.reel.core.model.ContentKind.MOVIE && maxEpCount <= 1 && !hasMultiEpisodeRemarks(allRemarks) -> com.reel.core.model.MediaKind.MOVIE
                contentClass.kind == com.reel.core.model.ContentKind.TV -> com.reel.core.model.MediaKind.SERIES
                else -> inferredKind
            }
            val keyRes = MergeKeyBuilder.build(primary.rawTitle, primary.year, kind, primary.siteKey, primary.vodId)
            val cat = CategoryMapper.classify(
                rawCategory = allRawCategories.ifBlank { primary.rawCategory },
                region = allRegions.ifBlank { primary.region },
                kind = kind,
                title = keyRes.cleanedTitle
            )

            // Normalized hits signal (0..1) + cross-source appearance weight
            val avgNormHits = entries.map { e ->
                val maxH = maxHitsBySite[e.siteKey] ?: 1L
                if (e.sourceHits > 0L) ln(1.0 + e.sourceHits) / ln(1.0 + maxH) else 0.35
            }.average()
            val distinctSites = entries.map { it.siteKey }.distinct().size
            val crossSourceBoost = 1.0 + 0.45 * (distinctSites - 1)
            val hotScore = avgNormHits * crossSourceBoost

            val directCandidateSiteKeys = routes.filter { it.routeType == RouteType.DIRECT.name }.map { it.siteKey }.toSet()
            val nonCloudSiteKeys = routes.filter { it.routeType != RouteType.CLOUD_DRIVE.name }.map { it.siteKey }.toSet()
            val isCloudOnly = routes.isNotEmpty() && nonCloudSiteKeys.isEmpty()

            val records = playabilityByFilm[mergeKey].orEmpty()
            val (playableCount, confidence) = computePlayabilityScore(directCandidateSiteKeys, records)
            val isBilibiliOnly = entries.all { e ->
                val meta = "${e.siteKey} ${e.siteName} ${e.rawCategory} ${e.rawPosterUrl.orEmpty()}"
                CategoryMapper.isBilibiliText(meta)
            }
            val fromDedicatedShortDramaSite = entries.any { e ->
                CategoryMapper.isShortDramaSite(e.siteKey, e.siteName)
            }
            val anyEntryShortDrama = entries.any { e ->
                CategoryMapper.isLikelyShortDrama(e.rawCategory, e.rawTitle, e.remarks)
            }
            val matchesKnownShortDramaTitle = sourceAggregator.normalizeKey(keyRes.cleanedTitle) in knownShortDramaTitles
            // Merged single-file short dramas (e.g. 量子/Type 3 short dramas) have remarks="已完结" with 1 single episode
            // (real TV series have multiple episodes; real movies have HD/TC/正片 instead of 已完结).
            val isSingleEpisodeCompletedShortDrama = existing?.tmdbId == null &&
                maxEpCount == 1 &&
                entries.any { it.remarks.trim() == "已完结" || it.remarks.trim() == "完结" || it.remarks.trim() == "全集" } &&
                contentClass.kind !in setOf(
                    com.reel.core.model.ContentKind.DOCUMENTARY,
                    com.reel.core.model.ContentKind.VARIETY,
                    com.reel.core.model.ContentKind.ANIME
                )
            val effectiveShortDrama = !isBilibiliOnly && !anyEntryAnime && (
                fromDedicatedShortDramaSite ||
                    anyEntryShortDrama ||
                    matchesKnownShortDramaTitle ||
                    isSingleEpisodeCompletedShortDrama ||
                    (contentClass.kind == com.reel.core.model.ContentKind.SHORT_DRAMA) ||
                    cat.isShortDrama
                )
            val effectiveContentKind = when {
                effectiveShortDrama -> com.reel.core.model.ContentKind.SHORT_DRAMA
                anyEntryAnime -> com.reel.core.model.ContentKind.ANIME
                else -> contentClass.kind
            }
            val effectiveUnifiedCategory = when {
                effectiveShortDrama -> "短剧漫剧"
                effectiveContentKind == com.reel.core.model.ContentKind.ANIME -> "动漫"
                effectiveContentKind == com.reel.core.model.ContentKind.VARIETY -> "综艺"
                effectiveContentKind == com.reel.core.model.ContentKind.DOCUMENTARY -> "纪录片"
                !effectiveContentKind.hotListEligible && effectiveContentKind != com.reel.core.model.ContentKind.UNKNOWN -> "其他"
                kind == com.reel.core.model.MediaKind.MOVIE && cat.unifiedCategory == "国产剧" -> "国产电影"
                kind == com.reel.core.model.MediaKind.SERIES && cat.unifiedCategory == "国产电影" -> "国产剧"
                else -> cat.unifiedCategory
            }
            val newRemarks = entries.firstOrNull { it.remarks.isNotBlank() }?.remarks.orEmpty()
            val firstSeenAt = HotRankingPolicy.resolveFirstSeenAt(existing?.firstSeenAt, now)
            val remarksChangedAt = HotRankingPolicy.resolveRemarksChangedAt(
                existingRemarks = existing?.latestRemarks,
                existingRemarksChangedAt = existing?.remarksChangedAt ?: 0L,
                newRemarks = newRemarks,
                now = now
            )
            val rankBreakdown = HotRankingPolicy.computeRankScore(
                baseHotScore = hotScore,
                playConfidence = confidence,
                playableSourceCount = playableCount,
                hotListEligible = effectiveContentKind.hotListEligible,
                firstSeenAt = firstSeenAt,
                remarksChangedAt = remarksChangedAt,
                tmdbId = existing?.tmdbId,
                tmdbRating = existing?.tmdbRating,
                now = now
            )

            val keepExistingPoster = existing != null &&
                (existing.tmdbId != null || isHighResPoster(existing.posterUrl))
            val pickedPosterEntry = if (keepExistingPoster) null else pickFastestPosterEntry(entries)
            films += AggregatedFilmEntity(
                mergeKey = mergeKey,
                title = keyRes.cleanedTitle,
                year = keyRes.effectiveYear ?: entries.firstNotNullOfOrNull { it.year },
                season = keyRes.season,
                kind = kind.name,
                isShortDrama = effectiveShortDrama,
                unifiedCategory = effectiveUnifiedCategory,
                region = entries.firstOrNull { it.region.isNotBlank() }?.region.orEmpty(),
                posterUrl = if (keepExistingPoster) existing?.posterUrl else pickedPosterEntry?.rawPosterUrl,
                posterReferer = if (keepExistingPoster) existing?.posterReferer else pickedPosterEntry?.posterReferer,
                backdropUrl = existing?.backdropUrl,
                tmdbId = existing?.tmdbId,
                tmdbRating = existing?.tmdbRating,
                synopsis = existing?.synopsis.orEmpty(),
                latestRemarks = newRemarks,
                isCloudOnly = isCloudOnly,
                playableSourceCount = playableCount,
                hotScore = hotScore,
                playConfidence = confidence,
                rankScore = rankBreakdown.finalScore,
                updatedAt = now,
                contentKind = effectiveContentKind.name,
                contentKindSignal = contentClass.signal.name,
                contentKindReason = contentClass.reason,
                firstSeenAt = firstSeenAt,
                remarksChangedAt = remarksChangedAt,
                scoreBreakdown = rankBreakdown.summary
            )
        }

        homeDao.replaceAllFilms(films)
        return films.size
    }

    /**
     * Recomputes contentKind immediately after TMDB enrichment writes back (Requirement #2),
     * ensuring Priority-1 TMDB signal takes effect without waiting for a full re-aggregation.
     */
    suspend fun onTmdbEnriched(
        mergeKey: String,
        enriched: MediaItem,
        now: Long = System.currentTimeMillis()
    ) {
        val tmdbId = enriched.tmdbId ?: return
        val existing = homeDao.getFilm(mergeKey) ?: return
        val contentClass = ContentClassifier.classifyFilm(
            tmdbId = tmdbId,
            tmdbMediaKind = enriched.kind,
            entries = emptyList()
        )
        val updatedRating = enriched.externalRatings.tmdb ?: existing.tmdbRating
        val rankBreakdown = HotRankingPolicy.computeRankScore(
            baseHotScore = existing.hotScore,
            playConfidence = existing.playConfidence,
            playableSourceCount = existing.playableSourceCount,
            hotListEligible = contentClass.kind.hotListEligible,
            firstSeenAt = existing.firstSeenAt,
            remarksChangedAt = existing.remarksChangedAt,
            tmdbId = tmdbId,
            tmdbRating = updatedRating,
            now = now
        )
        val updatedUnifiedCategory = when {
            existing.isShortDrama -> existing.unifiedCategory
            contentClass.kind == com.reel.core.model.ContentKind.ANIME -> "动漫"
            contentClass.kind == com.reel.core.model.ContentKind.VARIETY -> "综艺"
            contentClass.kind == com.reel.core.model.ContentKind.DOCUMENTARY -> "纪录片"
            enriched.kind == com.reel.core.model.MediaKind.MOVIE && existing.unifiedCategory == "国产剧" -> "国产电影"
            enriched.kind == com.reel.core.model.MediaKind.SERIES && existing.unifiedCategory == "国产电影" -> "国产剧"
            else -> existing.unifiedCategory
        }
        val updated = existing.copy(
            tmdbId = tmdbId,
            tmdbRating = updatedRating,
            posterUrl = enriched.posterUrl ?: existing.posterUrl,
            backdropUrl = enriched.backdropUrl ?: existing.backdropUrl,
            synopsis = enriched.synopsis.ifBlank { existing.synopsis },
            kind = enriched.kind.name,
            unifiedCategory = updatedUnifiedCategory,
            contentKind = contentClass.kind.name,
            contentKindSignal = contentClass.signal.name,
            contentKindReason = contentClass.reason,
            rankScore = rankBreakdown.finalScore,
            scoreBreakdown = rankBreakdown.summary,
            updatedAt = now
        )
        homeDao.upsertFilms(listOf(updated))
    }

    suspend fun onPosterUpgraded(
        mergeKey: String,
        posterUrl: String,
        posterReferer: String?
    ) {
        val existing = homeDao.getFilm(mergeKey) ?: return
        homeDao.upsertFilms(
            listOf(
                existing.copy(
                    posterUrl = posterUrl,
                    posterReferer = posterReferer
                )
            )
        )
    }

    /**
     * Incrementally updates a single film's playability score & rankScore in Room so UI Flow updates immediately.
     */
    suspend fun refreshSingleFilmPlayability(
        mergeKey: String,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val existing = homeDao.getFilm(mergeKey) ?: return false
        val routes = homeDao.getRoutesForFilm(mergeKey)
        val directCandidateSiteKeys = routes.filter { it.routeType == RouteType.DIRECT.name }.map { it.siteKey }.toSet()
        val nonCloudSiteKeys = routes.filter { it.routeType != RouteType.CLOUD_DRIVE.name }.map { it.siteKey }.toSet()
        val isCloudOnly = routes.isNotEmpty() && nonCloudSiteKeys.isEmpty()
        val records = playabilityDao.getForFilm(mergeKey)
        val (playableCount, confidence) = computePlayabilityScore(directCandidateSiteKeys, records)
        val kindEligible = com.reel.core.model.ContentKind.fromNameOrUnknown(existing.contentKind).hotListEligible
        val rankBreakdown = HotRankingPolicy.computeRankScore(
            baseHotScore = existing.hotScore,
            playConfidence = confidence,
            playableSourceCount = playableCount,
            hotListEligible = kindEligible,
            firstSeenAt = existing.firstSeenAt,
            remarksChangedAt = existing.remarksChangedAt,
            tmdbId = existing.tmdbId,
            tmdbRating = existing.tmdbRating,
            now = now
        )
        val updated = existing.copy(
            isCloudOnly = isCloudOnly,
            playableSourceCount = playableCount,
            playConfidence = confidence,
            rankScore = rankBreakdown.finalScore,
            scoreBreakdown = rankBreakdown.summary,
            updatedAt = now
        )
        homeDao.upsertFilms(listOf(updated))
        return playableCount > 0
    }

    private fun sitePriorityTier(site: SiteConfig): Int {
        if (isCloudOrMetaSite(site)) return 3
        val text = "${site.name} ${site.api} ${site.key}".lowercase()
        if (text.contains("听书") || text.contains("儿歌") || text.contains("直播") ||
            text.contains("音乐") || text.contains("ktv") || text.contains("体育")
        ) return 2
        if (text.contains("秒播") || text.contains("采集") || site.type == 0 || site.type == 1) return 0
        // Keep 红果短剧 / dedicated short-drama sites in tier 1 so they are regularly refreshed
        return 1
    }

    private fun isCloudOrMetaSite(site: SiteConfig): Boolean =
        com.reel.core.source.adapter.CloudDriveClassifier.isCloudOrMetaSite(site)

    /**
     * Prefers fast, reliable poster CDNs (TMDB / CMS CDNs like lzzyimg/ffzyimg/bfzy) over slow Type 3 spider hosts.
     */
    private fun pickFastestPosterEntry(entries: List<SourceEntryEntity>): SourceEntryEntity? {
        val withPoster = entries.filter { !it.rawPosterUrl.isNullOrBlank() }
        if (withPoster.size <= 1) return withPoster.firstOrNull()
        return withPoster.minByOrNull { e ->
            val u = e.rawPosterUrl.orEmpty().lowercase()
            when {
                u.contains("tmdb.org") -> 0
                u.contains("lzzyimg") || u.contains("lziapi") || u.contains("ffzy") || u.contains("wwzy") || u.contains("cdn") -> 1
                !e.posterReferer.isNullOrBlank() -> 2
                else -> 3
            }
        }
    }

    companion object {
        /**
         * Computes (playableSourceCount, playConfidence) per Appendix §3:
         * - Only non-cloud-drive sources can count as playable.
         * - Local play feedback (success/fail counts) takes priority over pre-check results.
         */
        fun computePlayabilityScore(
            nonCloudSiteKeys: Set<String>,
            records: List<PlayabilityRecordEntity>
        ): Pair<Int, Double> {
            val validRecords = records.filter { it.siteKey in nonCloudSiteKeys }
            var playableCount = 0
            var bestConfidence = 0.0

            for (rec in validRecords) {
                val localPass = rec.playSuccessCount > 0 && rec.playSuccessCount >= rec.playFailCount
                val localFailOverride = rec.playFailCount > rec.playSuccessCount && rec.lastFailAt >= rec.lastCheckedAt
                val precheckPass = rec.checkStatus == PlayabilityStatus.PASSED.name && !localFailOverride
                if (localPass || precheckPass) {
                    playableCount++
                    val speedFactor = when (val ms = rec.latencyMs) {
                        null -> 0.85
                        in 0..400 -> 1.0
                        in 401..1200 -> 0.9
                        else -> 0.75
                    }
                    val feedbackBonus = if (localPass) 1.15 else 1.0
                    val failPenalty = if (rec.playFailCount > 0) (1.0 / (1.0 + 0.35 * rec.playFailCount)) else 1.0
                    val c = speedFactor * feedbackBonus * failPenalty
                    if (c > bestConfidence) bestConfidence = c
                }
            }
            if (playableCount == 0) return 0 to 0.0
            val multiSourceBonus = 1.0 + 0.15 * (playableCount - 1).coerceAtMost(3)
            return playableCount to (bestConfidence * multiSourceBonus)
        }

        private val MULTI_EP_REMARKS_REGEX = Regex("(?:第|更新至|全|共)\\s*\\d+\\s*集|更新至\\s*\\d+|全\\s*\\d+\\s*集")

        private fun hasMultiEpisodeRemarks(remarks: String): Boolean =
            MULTI_EP_REMARKS_REGEX.containsMatchIn(remarks)

        private fun inferKind(
            rawCategory: String,
            remarks: String = "",
            maxEpCount: Int = 0
        ): com.reel.core.model.MediaKind = when {
            CategoryMapper.isAnimeOrDonghua(rawCategory) -> com.reel.core.model.MediaKind.ANIME
            rawCategory.contains("综艺") -> com.reel.core.model.MediaKind.VARIETY
            rawCategory.contains("纪录") || rawCategory.contains("记录片") -> com.reel.core.model.MediaKind.DOCUMENTARY
            // Check explicit movie categories ("剧情片", "喜剧片", "动作片", "电影") BEFORE checking generic "剧"!
            CategoryMapper.isExplicitMovieCategory(rawCategory) && maxEpCount <= 1 && !hasMultiEpisodeRemarks(remarks) ->
                com.reel.core.model.MediaKind.MOVIE
            CategoryMapper.isExplicitSeriesCategory(rawCategory) || maxEpCount >= 2 || hasMultiEpisodeRemarks(remarks) ->
                com.reel.core.model.MediaKind.SERIES
            else -> com.reel.core.model.MediaKind.MOVIE
        }

        fun isHighResPoster(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val u = url.lowercase()
            // Reject known small-thumbnail resize variants even on major CDNs
            if (u.contains("s_ratio_poster") || u.contains("m_ratio_poster") ||
                u.contains("/subject/s/") || u.contains("/subject/m/") ||
                u.contains("_180_") || u.contains("_195_") || u.contains("_220_") || u.contains("_260_") ||
                u.contains("/220") || u.contains("/260") || u.contains("w=180") || u.contains("w=200")
            ) {
                return false
            }
            return u.contains("image.tmdb.org") ||
                (u.contains("doubanio.com") && (u.contains("l_ratio_poster") || u.contains("/subject/l/"))) ||
                u.contains("iqiyipic.com") ||
                u.contains("gtimg.com") ||
                u.contains("ykimg.com")
        }
    }
}
