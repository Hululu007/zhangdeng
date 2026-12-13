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
            overwriteSources = true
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
}
