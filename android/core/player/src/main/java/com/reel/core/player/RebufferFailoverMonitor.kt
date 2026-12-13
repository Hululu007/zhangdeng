package com.reel.core.player

import java.util.concurrent.ConcurrentHashMap

/**
 * Pure state machine that detects severe mid-playback rebuffering (peak-hour CDN congestion)
 * while ignoring initial startup buffering, pauses, and user-initiated seeks.
 */
class RebufferFailoverMonitor(
    private val prolongedStallThresholdMs: Long = 8_000L,
    private val frequentWindowMs: Long = 60_000L,
    private val frequentRebufferThreshold: Int = 3,
    private val minMeaningfulRebufferMs: Long = 1_200L,
    private val seekGracePeriodMs: Long = 3_000L
) {
    private var hasReachedReady = false
    private var lastSeekAtMs = 0L
    private var bufferingStartedAtMs = 0L
    private var triggered = false
    private val rebufferTimestamps = ArrayDeque<Long>()

    fun reset() {
        hasReachedReady = false
        lastSeekAtMs = 0L
        bufferingStartedAtMs = 0L
        triggered = false
        rebufferTimestamps.clear()
    }

    fun onUserSeek(nowMs: Long) {
        lastSeekAtMs = nowMs
        bufferingStartedAtMs = 0L
    }

    fun onPlaybackReady(nowMs: Long) {
        if (!hasReachedReady) {
            hasReachedReady = true
            bufferingStartedAtMs = 0L
            return
        }
        val started = bufferingStartedAtMs
        bufferingStartedAtMs = 0L
        if (started > 0L && nowMs - started >= minMeaningfulRebufferMs) {
            recordRebuffer(nowMs)
        }
    }

    fun onBufferingStarted(nowMs: Long, isPlayingIntent: Boolean) {
        if (!hasReachedReady || !isPlayingIntent || triggered) return
        if (lastSeekAtMs > 0L && nowMs - lastSeekAtMs < seekGracePeriodMs) return
        if (bufferingStartedAtMs == 0L) {
            bufferingStartedAtMs = nowMs
        }
    }

    fun onPausedOrEnded() {
        bufferingStartedAtMs = 0L
    }

    /**
     * Periodic check (e.g. every 1s). Returns a non-null reason string once if severe rebuffering is detected.
     */
    fun checkTrigger(nowMs: Long, isPlayingIntent: Boolean): String? {
        if (!hasReachedReady || !isPlayingIntent || triggered) return null

        // 1. Single prolonged stall (>= 8s continuous buffering)
        val started = bufferingStartedAtMs
        if (started > 0L && nowMs - started >= prolongedStallThresholdMs) {
            triggered = true
            return "rebuffer_stall_${(nowMs - started) / 1000L}s"
        }

        // 2. Frequent stuttering (>= 3 meaningful rebuffers in 60s rolling window)
        pruneOld(nowMs)
        if (rebufferTimestamps.size >= frequentRebufferThreshold) {
            triggered = true
            return "rebuffer_frequent_${rebufferTimestamps.size}_in_60s"
        }

        return null
    }

    private fun recordRebuffer(nowMs: Long) {
        rebufferTimestamps.addLast(nowMs)
        pruneOld(nowMs)
    }

    private fun pruneOld(nowMs: Long) {
        while (rebufferTimestamps.isNotEmpty() && nowMs - rebufferTimestamps.first() > frequentWindowMs) {
            rebufferTimestamps.removeFirst()
        }
    }
}

/**
 * In-memory session cooldown registry for sites that stalled severely during peak hours.
 * Cooled-down sites are deprioritized for 15 minutes during automatic failover.
 */
object RouteCooldownRegistry {
    private const val DEFAULT_COOLDOWN_MS = 15 * 60 * 1000L
    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()

    fun markCongested(siteKey: String, nowMs: Long = System.currentTimeMillis(), ttlMs: Long = DEFAULT_COOLDOWN_MS) {
        if (siteKey.isBlank()) return
        cooldownUntilMs[siteKey] = nowMs + ttlMs
    }

    fun isCooledDown(siteKey: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (siteKey.isBlank()) return false
        val until = cooldownUntilMs[siteKey] ?: return false
        if (nowMs >= until) {
            cooldownUntilMs.remove(siteKey, until)
            return false
        }
        return true
    }

    fun clear() {
        cooldownUntilMs.clear()
    }
}
