package com.reel.core.data.sync

import com.reel.core.model.HomeSectionDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMergeEngineTest {

    @Test
    fun mergeHistories_prefersNewerTimestampAndRespectsTombstone() {
        val local = listOf(
            SyncHistoryRecord("s1:100", "繁花", null, null, "s1", "量子", "100", 2, "第3集", 120_000, 2700_000, updatedAt = 1000L),
            SyncHistoryRecord("s1:200", "旧片", null, null, "s1", "量子", "200", 0, "第1集", 60_000, 2700_000, updatedAt = 1000L)
        )
        val remote = listOf(
            SyncHistoryRecord("s1:100", "繁花", null, null, "s1", "量子", "100", 3, "第4集", 350_000, 2700_000, updatedAt = 2000L),
            SyncHistoryRecord("s1:300", "风生水起", null, null, "s1", "量子", "300", 0, "第1集", 90_000, 2700_000, updatedAt = 1500L)
        )
        val remoteTombstones = mapOf("s1:200" to 1800L)

        val res = SyncMergeEngine.mergeHistories(local, remote, emptyMap(), remoteTombstones)
        assertEquals(2, res.upserts.size)
        assertEquals(350_000L, res.upserts.first { it.mediaId == "s1:100" }.positionMs)
        assertTrue(res.upserts.any { it.mediaId == "s1:300" })
        assertEquals(listOf("s1:200"), res.deletes)
    }

    @Test
    fun mergeSources_smartDedupAddsUpdatesDeletesAndProtectsEmptyDevice() {
        val srcA = SyncSourceRecord("idA", "url:https://a.json", "源A", "https://a.json", "{}", 10, 0, true, updatedAt = 1000L)
        val srcB = SyncSourceRecord("idB", "url:https://b.json", "源B", "https://b.json", "{}", 20, 0, true, updatedAt = 1000L)
        val srcAUpdated = srcA.copy(id = "otherDeviceIdA", name = "源A-新", updatedAt = 2000L)
        val srcC = SyncSourceRecord("idC", "url:https://c.json", "源C", "https://c.json", "{}", 5, 0, true, updatedAt = 1500L)

        // 1. Empty device must NOT wipe existing sources
        val emptyRes = SyncMergeEngine.mergeSources(listOf(srcA, srcB), emptyList(), emptyMap(), emptyMap())
        assertTrue(emptyRes.upserts.isEmpty())
        assertTrue(emptyRes.deletes.isEmpty())

        // 2. Smart merge: update A (preserving local idA), add C, delete B via tombstone
        val mergeRes = SyncMergeEngine.mergeSources(
            local = listOf(srcA, srcB),
            remote = listOf(srcAUpdated, srcC),
            localTombstones = emptyMap(),
            remoteTombstones = mapOf("url:https://b.json" to 1900L)
        )
        assertEquals(2, mergeRes.upserts.size)
        assertEquals("idA", mergeRes.upserts.first { it.fingerprint == "url:https://a.json" }.id)
        assertEquals("源A-新", mergeRes.upserts.first { it.fingerprint == "url:https://a.json" }.name)
        assertTrue(mergeRes.upserts.any { it.fingerprint == "url:https://c.json" })
        assertEquals(listOf("idB"), mergeRes.deletes)

        // 3. Manual overwrite replaces all local sources
        val overwriteRes = SyncMergeEngine.mergeSources(
            local = listOf(srcA, srcB),
            remote = listOf(srcC),
            localTombstones = emptyMap(),
            remoteTombstones = emptyMap(),
            overwriteSources = true,
            nowMs = 1500L
        )
        assertEquals(listOf(srcC), overwriteRes.upserts)
        assertEquals(setOf("idA", "idB"), overwriteRes.deletes.toSet())
    }

    @Test
    fun mergeHomeSections_preservesTvShortDramaRedLine() {
        val tvLocal = HomeSectionDefaults.DEFAULT_SECTIONS + com.reel.core.model.HomeSectionPref("short_drama", "短剧精选", false)
        val phoneRemote = SyncHomeSectionsPayload(
            updatedAt = 5000L,
            originDeviceType = SyncDeviceType.PHONE,
            items = (HomeSectionDefaults.DEFAULT_SECTIONS.reversed().map {
                SyncHomeSectionItem(it.id, enabled = true)
            }) + SyncHomeSectionItem("short_drama", enabled = true)
        )

        val mergedTv = SyncMergeEngine.mergeHomeSections(tvLocal, 1000L, phoneRemote, targetIsTv = true)
        assertNotNull(mergedTv)
        // TV keeps short_drama=false even though phone sent short_drama=true
        assertEquals(false, mergedTv!!.first { it.id == "short_drama" }.enabled)
        // Older remote payload is ignored
        assertNull(SyncMergeEngine.mergeHomeSections(tvLocal, 9000L, phoneRemote, targetIsTv = true))
    }

    @Test
    fun syncModels_serializeAndDeserializeRoundTrip() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val beacon = SyncBeacon("dev1", "我的手机", SyncDeviceType.PHONE, "123456", 18960)
        val encodedBeacon = json.encodeToString(SyncBeacon.serializer(), beacon)
        assertEquals(beacon, json.decodeFromString(SyncBeacon.serializer(), encodedBeacon))

        val snapshot = LamplitSyncSnapshot(
            deviceId = "dev1",
            deviceName = "我的手机",
            deviceType = SyncDeviceType.PHONE,
            histories = listOf(SyncHistoryRecord("s1:1", "繁花", siteKey = "s1", siteName = "量子", vodId = "1", positionMs = 12345L, updatedAt = 999L))
        )
        val encodedSnap = json.encodeToString(LamplitSyncSnapshot.serializer(), snapshot)
        val decodedSnap = json.decodeFromString(LamplitSyncSnapshot.serializer(), encodedSnap)
        assertEquals(1, decodedSnap.histories.size)
        assertEquals(12345L, decodedSnap.histories[0].positionMs)

        val handoff = HandoffPlayRequest(
            fromDeviceName = "我的手机",
            mediaId = "s1:1",
            title = "繁花",
            siteKey = "s1",
            vodId = "1",
            episodeIndex = 2,
            positionMs = 60_000L
        )
        val encodedHandoff = json.encodeToString(HandoffPlayRequest.serializer(), handoff)
        assertEquals(handoff, json.decodeFromString(HandoffPlayRequest.serializer(), encodedHandoff))
    }

    @Test
    fun mergesSkipConfigsAndCustomLists() {
        val localSkips = listOf(SyncSkipConfig("m1", introSeconds = 60, outroSeconds = 0))
        val remoteSkips = listOf(
            SyncSkipConfig("m1", introSeconds = 60, outroSeconds = 90),
            SyncSkipConfig("m2", introSeconds = 45, outroSeconds = 30)
        )
        val mergedSkips = SyncMergeEngine.mergeSkipConfigs(localSkips, remoteSkips)
        assertEquals(2, mergedSkips.size)
        assertEquals(90, mergedSkips.first { it.mediaKey == "m1" }.outroSeconds)

        val localLists = listOf(
            SyncCustomList("周末影单", 100L, listOf(SyncCustomListItem("a", "A", addedAt = 10L)))
        )
        val remoteLists = listOf(
            SyncCustomList("周末影单", 100L, listOf(SyncCustomListItem("a", "A", addedAt = 10L), SyncCustomListItem("b", "B", addedAt = 20L))),
            SyncCustomList("给爸妈的剧单", 200L, listOf(SyncCustomListItem("c", "C", addedAt = 30L)))
        )
        val mergedLists = SyncMergeEngine.mergeCustomLists(localLists, remoteLists)
        assertEquals(2, mergedLists.size)
        assertEquals(2, mergedLists.first { it.name == "周末影单" }.items.size)
    }

    @Test
    fun syncHistoryPreservesSnapshotFields() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val rec = SyncHistoryRecord(
            mediaId = "m1",
            title = "测试片",
            siteKey = "s1",
            siteName = "主源",
            vodId = "v1",
            episodeIndex = 2,
            episodeName = "第3集",
            positionMs = 45_000L,
            durationMs = 180_000L,
            updatedAt = 1000L,
            routeFlag = "ffm3u8",
            rawPlayUrl = "https://example.com/ep3.m3u8"
        )
        val decoded = json.decodeFromString(SyncHistoryRecord.serializer(), json.encodeToString(SyncHistoryRecord.serializer(), rec))
        assertEquals("ffm3u8", decoded.routeFlag)
        assertEquals("https://example.com/ep3.m3u8", decoded.rawPlayUrl)
    }

    @Test
    fun mergeHistories_threeTierPreservesCoversWithoutLeakingRawPlayUrlAcrossEpisodes() {
        // Case 1: Remote is newer (Ep 5) with blank poster/rawUrl; local is older (Ep 1) with poster + Ep 1 rawUrl.
        // Expected: posterUrl/backdropUrl preserved, site/vod/flag preserved (same site), rawPlayUrl MUST NOT leak from Ep 1!
        val localEp1 = SyncHistoryRecord(
            mediaId = "m1",
            title = "布鲁伊",
            posterUrl = "https://img/poster.jpg",
            backdropUrl = "https://img/backdrop.jpg",
            siteKey = "s1",
            siteName = "主源",
            vodId = "v1",
            episodeIndex = 0,
            episodeName = "第1集",
            positionMs = 10_000L,
            durationMs = 420_000L,
            updatedAt = 1000L,
            routeFlag = "ffm3u8",
            rawPlayUrl = "https://example.com/ep1.m3u8"
        )
        val remoteEp5Sparse = SyncHistoryRecord(
            mediaId = "m1",
            title = "布鲁伊",
            posterUrl = null,
            backdropUrl = "",
            siteKey = "s1",
            siteName = "",
            vodId = "",
            episodeIndex = 4,
            episodeName = "第5集",
            positionMs = 95_000L,
            durationMs = 420_000L,
            updatedAt = 2000L,
            routeFlag = "",
            rawPlayUrl = ""
        )
        val res1 = SyncMergeEngine.mergeHistories(listOf(localEp1), listOf(remoteEp5Sparse), emptyMap(), emptyMap())
        assertEquals(1, res1.upserts.size)
        val merged1 = res1.upserts.first()
        assertEquals("https://img/poster.jpg", merged1.posterUrl)
        assertEquals("https://img/backdrop.jpg", merged1.backdropUrl)
        assertEquals("主源", merged1.siteName)
        assertEquals("v1", merged1.vodId)
        assertEquals("ffm3u8", merged1.routeFlag)
        assertEquals("", merged1.rawPlayUrl) // NEVER leak Ep 1 URL into Ep 5!

        // Case 2: Same site + same route + same episode -> rawPlayUrl IS safely preserved.
        val remoteEp1Sparse = localEp1.copy(posterUrl = null, routeFlag = "", rawPlayUrl = "", updatedAt = 2000L, positionMs = 20_000L)
        val res2 = SyncMergeEngine.mergeHistories(listOf(localEp1), listOf(remoteEp1Sparse), emptyMap(), emptyMap())
        assertEquals("https://example.com/ep1.m3u8", res2.upserts.first().rawPlayUrl)
        assertEquals("https://img/poster.jpg", res2.upserts.first().posterUrl)

        // Case 3: Local is newer but missing posterUrl, older remote has posterUrl -> enriched local MUST be upserted.
        val localNewerSparse = localEp1.copy(posterUrl = null, updatedAt = 3000L)
        val remoteOlderFull = localEp1.copy(posterUrl = "https://img/hd.jpg", updatedAt = 1000L)
        val res3 = SyncMergeEngine.mergeHistories(listOf(localNewerSparse), listOf(remoteOlderFull), emptyMap(), emptyMap())
        assertEquals(1, res3.upserts.size)
        assertEquals(3000L, res3.upserts.first().updatedAt)
        assertEquals("https://img/hd.jpg", res3.upserts.first().posterUrl)

        // Case 4: Different siteKey -> site-level vodId/routeFlag/rawPlayUrl MUST NOT leak across sites.
        val remoteOtherSite = localEp1.copy(
            siteKey = "s2", siteName = "", vodId = "", routeFlag = "", rawPlayUrl = "", updatedAt = 2500L
        )
        val res4 = SyncMergeEngine.mergeHistories(listOf(localEp1), listOf(remoteOtherSite), emptyMap(), emptyMap())
        val merged4 = res4.upserts.first()
        assertEquals("https://img/poster.jpg", merged4.posterUrl)
        assertEquals("", merged4.vodId)
        assertEquals("", merged4.routeFlag)
        assertEquals("", merged4.rawPlayUrl)

        // Case 5: Watchlist preserves non-blank posterUrl even when newer record is blank.
        val localWl = SyncWatchlistRecord("m1", "布鲁伊", posterUrl = "https://img/wl.jpg", addedAt = 1000L)
        val remoteWl = SyncWatchlistRecord("m1", "布鲁伊", posterUrl = null, addedAt = 2000L)
        val wlRes = SyncMergeEngine.mergeWatchlist(listOf(localWl), listOf(remoteWl), emptyMap(), emptyMap())
        assertEquals("https://img/wl.jpg", wlRes.upserts.first().posterUrl)
    }

    @Test
    fun mergeSources_overwriteClearsOldTombstonesAndSurvivesSubsequentSilentSync() {
        val srcA = SyncSourceRecord("idA", "url:https://a.json", "源A", "https://a.json", "{}", 10, 0, true, updatedAt = 1000L)
        val padTombstones = mapOf("url:https://a.json" to 5000L)

        // Step 1: Phone pushes srcA (old updatedAt=1000) with overwriteSources=true at nowMs=6000
        val overwriteRes = SyncMergeEngine.mergeSources(
            local = emptyList(),
            remote = listOf(srcA),
            localTombstones = padTombstones,
            remoteTombstones = emptyMap(),
            overwriteSources = true,
            nowMs = 6000L
        )
        assertEquals(1, overwriteRes.upserts.size)
        val overwrittenA = overwriteRes.upserts.first()
        assertTrue(overwrittenA.updatedAt >= 6000L)
        assertTrue("url:https://a.json" !in overwriteRes.mergedTombstones)

        // Step 2: Follow-up silent sync (overwriteSources=false) MUST NOT delete the overwritten source
        val silentFollowUp = SyncMergeEngine.mergeSources(
            local = listOf(overwrittenA),
            remote = listOf(srcA),
            localTombstones = overwriteRes.mergedTombstones,
            remoteTombstones = emptyMap(),
            overwriteSources = false
        )
        assertTrue(silentFollowUp.deletes.isEmpty())
    }

    @Test
    fun mergeSources_overwriteBeatsAheadClockTombstone() {
        val srcA = SyncSourceRecord("idA", "url:https://a.json", "源A", "https://a.json", "{}", 10, 0, true, updatedAt = 1000L)
        val aheadPadTombstones = mapOf("url:https://a.json" to 9000L)

        val overwriteRes = SyncMergeEngine.mergeSources(
            local = emptyList(),
            remote = listOf(srcA),
            localTombstones = aheadPadTombstones,
            remoteTombstones = emptyMap(),
            overwriteSources = true,
            nowMs = 6000L
        )
        assertEquals(1, overwriteRes.upserts.size)
        val overwrittenA = overwriteRes.upserts.first()
        assertEquals(9001L, overwrittenA.updatedAt)
        assertTrue("url:https://a.json" !in overwriteRes.mergedTombstones)

        // Even if the old ahead-clock tombstone lingered elsewhere, updatedAt=9001 still survives
        val followUp = SyncMergeEngine.mergeSources(
            local = listOf(overwrittenA),
            remote = listOf(srcA),
            localTombstones = overwriteRes.mergedTombstones,
            remoteTombstones = aheadPadTombstones,
            overwriteSources = false
        )
        assertTrue(followUp.deletes.isEmpty())
    }

    @Test
    fun mergeSources_freshEmptyPadReceivesPhoneSources() {
        val srcA = SyncSourceRecord("idA", "url:https://a.json", "源A", "https://a.json", "{}", 10, 0, true, updatedAt = 1000L)
        val srcB = SyncSourceRecord("idB", "url:https://b.json", "源B", "https://b.json", "{}", 5, 0, true, updatedAt = 1200L)

        val normalRes = SyncMergeEngine.mergeSources(
            local = emptyList(),
            remote = listOf(srcA, srcB),
            localTombstones = emptyMap(),
            remoteTombstones = emptyMap(),
            overwriteSources = false
        )
        assertEquals(2, normalRes.upserts.size)
        assertTrue(normalRes.deletes.isEmpty())

        val overwriteRes = SyncMergeEngine.mergeSources(
            local = emptyList(),
            remote = listOf(srcA, srcB),
            localTombstones = emptyMap(),
            remoteTombstones = emptyMap(),
            overwriteSources = true,
            nowMs = 5000L
        )
        assertEquals(2, overwriteRes.upserts.size)
        assertTrue(overwriteRes.upserts.all { it.updatedAt >= 5000L })
        assertTrue(overwriteRes.deletes.isEmpty())
    }
}
