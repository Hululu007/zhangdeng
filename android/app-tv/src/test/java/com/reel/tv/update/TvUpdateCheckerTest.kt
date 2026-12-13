package com.reel.tv.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvUpdateCheckerTest {

    @Test
    fun parseLatestTvRelease_filtersPhoneOnlyReleasesAndFindsTvApk() {
        val json = """
            [
              {
                "tag_name": "v0.3.0",
                "draft": false,
                "prerelease": false,
                "body": "Phone only release",
                "assets": [
                  {"name": "zhangdeng-v0.3.0-release.apk", "browser_download_url": "https://example.com/phone.apk"}
                ]
              },
              {
                "tag_name": "tv-v0.2.0",
                "draft": false,
                "prerelease": false,
                "body": "TV update",
                "assets": [
                  {"name": "zhangdeng-tv-v0.2.0-release.apk", "browser_download_url": "https://example.com/tv.apk"}
                ]
              }
            ]
        """.trimIndent()

        val found = TvUpdateChecker.parseLatestTvRelease(json, currentVersionName = "0.1.0")
        assertEquals("0.2.0", found?.versionName)
        assertEquals("https://example.com/tv.apk", found?.downloadUrl)

        val alreadyLatest = TvUpdateChecker.parseLatestTvRelease(json, currentVersionName = "0.2.0")
        assertNull(alreadyLatest)
    }

    @Test
    fun parsePrimaryTvVersionJson_parsesTvTagAndRejectsPhoneOnlyPayload() {
        val tvJson = """
            {
              "versionName": "0.1.10",
              "tag": "tv-v0.1.10",
              "notes": "TV Worker direct update",
              "downloadUrl": "https://dl.chenzijian.cn/zhangdeng/zhangdeng-tv-v0.1.10-release.apk"
            }
        """.trimIndent()
        val tvFound = TvUpdateChecker.parsePrimaryTvVersionJson(tvJson, currentVersionName = "0.1.9")
        assertEquals("0.1.10", tvFound?.versionName)
        assertEquals("https://dl.chenzijian.cn/zhangdeng/zhangdeng-tv-v0.1.10-release.apk", tvFound?.downloadUrl)
        assertEquals("TV Worker direct update", tvFound?.releaseNotes)

        val phoneJson = """
            {
              "versionName": "0.2.14",
              "tag": "v0.2.14",
              "notes": "Phone release",
              "downloadUrl": "https://dl.chenzijian.cn/zhangdeng/latest.apk"
            }
        """.trimIndent()
        val rejected = runCatching {
            TvUpdateChecker.parsePrimaryTvVersionJson(phoneJson, currentVersionName = "0.1.9")
        }.isFailure
        org.junit.Assert.assertTrue("TV updater must reject Phone-only version.json to trigger TV fallback", rejected)
    }
}
