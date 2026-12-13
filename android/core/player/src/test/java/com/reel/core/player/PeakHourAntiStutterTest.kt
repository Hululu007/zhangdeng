package com.reel.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeakHourAntiStutterTest {

    @Test
    fun `HlsPlaylistParser extracts relative and absolute segments from media playlist`() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg_0001.ts
            #EXTINF:5.5,
            /cdn/seg_0002.ts?token=abc
            #EXTINF:6.0,
            https://other.cdn.example.com/seg_0003.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val segs = HlsPlaylistParser.parseMediaSegments("https://video.example.com/live/ep1/index.m3u8", m3u8)
        assertEquals(
            listOf(
                "https://video.example.com/live/ep1/seg_0001.ts",
                "https://video.example.com/cdn/seg_0002.ts?token=abc",
                "https://other.cdn.example.com/seg_0003.ts"
            ),
            segs
        )
    }

    @Test
    fun `HlsPlaylistParser skips master playlists and byte-range playlists`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080
            1080p/index.m3u8
        """.trimIndent()
        assertTrue(HlsPlaylistParser.parseMediaSegments("https://a.com/master.m3u8", master).isEmpty())

        val byteRange = """
            #EXTM3U
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:100000@0
            video.mp4
        """.trimIndent()
        assertTrue(HlsPlaylistParser.parseMediaSegments("https://a.com/br.m3u8", byteRange).isEmpty())
    }

    @Test
    fun `RebufferFailoverMonitor triggers on prolonged mid-playback stall but ignores startup and seek`() {
        val monitor = RebufferFailoverMonitor(
            prolongedStallThresholdMs = 8_000L,
            frequentWindowMs = 60_000L,
            frequentRebufferThreshold = 3,
            minMeaningfulRebufferMs = 1_200L,
            seekGracePeriodMs = 3_000L
        )

        // Startup buffering before first ready should NOT trigger
        monitor.onBufferingStarted(1_000L, isPlayingIntent = true)
        assertNull(monitor.checkTrigger(15_000L, isPlayingIntent = true))

        // First ready reached
        monitor.onPlaybackReady(16_000L)

        // Buffering right after user seek (within 3s grace) should NOT trigger
        monitor.onUserSeek(20_000L)
        monitor.onBufferingStarted(21_000L, isPlayingIntent = true)
        assertNull(monitor.checkTrigger(35_000L, isPlayingIntent = true))

        // Genuine mid-playback stall >= 8s triggers once
        monitor.onBufferingStarted(40_000L, isPlayingIntent = true)
        assertNull(monitor.checkTrigger(47_000L, isPlayingIntent = true))
        val reason = monitor.checkTrigger(48_500L, isPlayingIntent = true)
        assertNotNull(reason)
        assertTrue(reason!!.startsWith("rebuffer_stall_"))
        // Should only fire once per session until reset()
        assertNull(monitor.checkTrigger(55_000L, isPlayingIntent = true))
    }

    @Test
    fun `RebufferFailoverMonitor triggers on 3 meaningful rebuffers within 60 seconds`() {
        val monitor = RebufferFailoverMonitor()
        monitor.onPlaybackReady(1_000L)

        // Micro-glitch (< 1.2s) should be ignored
        monitor.onBufferingStarted(5_000L, isPlayingIntent = true)
        monitor.onPlaybackReady(5_500L)
        assertNull(monitor.checkTrigger(6_000L, isPlayingIntent = true))

        // 3 meaningful rebuffers (>= 1.2s each) inside 60s
        monitor.onBufferingStarted(10_000L, isPlayingIntent = true)
        monitor.onPlaybackReady(12_000L)
        monitor.onBufferingStarted(20_000L, isPlayingIntent = true)
        monitor.onPlaybackReady(22_500L)
        assertNull(monitor.checkTrigger(25_000L, isPlayingIntent = true))

        monitor.onBufferingStarted(30_000L, isPlayingIntent = true)
        monitor.onPlaybackReady(32_000L)
        val reason = monitor.checkTrigger(33_000L, isPlayingIntent = true)
        assertNotNull(reason)
        assertTrue(reason!!.startsWith("rebuffer_frequent_3"))
    }

    @Test
    fun `RouteCooldownRegistry marks congested sites and expires after TTL`() {
        RouteCooldownRegistry.clear()
        RouteCooldownRegistry.markCongested("site_slow", nowMs = 1_000L, ttlMs = 10_000L)
        assertTrue(RouteCooldownRegistry.isCooledDown("site_slow", nowMs = 5_000L))
        assertFalse(RouteCooldownRegistry.isCooledDown("site_fast", nowMs = 5_000L))
        assertFalse(RouteCooldownRegistry.isCooledDown("site_slow", nowMs = 11_000L))
        RouteCooldownRegistry.clear()
    }
}
