package com.reel.core.player

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecList
import android.os.Build

enum class TvDeviceTier(val displayName: String) {
    HIGH_END_BLURAY("蓝光旗舰"),
    STANDARD_TV("标准智能电视"),
    LOW_RAM_STB("轻量机顶盒")
}

data class TvHardwareProfile(
    val tier: TvDeviceTier,
    val totalRamMb: Int,
    val cpuCores: Int,
    val supportsHardware4kHevc: Boolean,
    val vodTargetBufferBytes: Int,
    val vodMinBufferMs: Int,
    val vodMaxBufferMs: Int,
    val liveMinBufferMs: Int,
    val liveMaxBufferMs: Int,
    val livePlaybackBufferMs: Int,
    val liveRebufferMs: Int,
    val forceHighestSupportedBitrate: Boolean,
    val maxVideoHeight: Int,
    val enableSeamlessFrameRateSwitch: Boolean,
    val imageCacheRamPercent: Double,
    val deviceSummary: String
) {
    companion object {
        fun detect(context: Context): TvHardwareProfile {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).toInt().coerceAtLeast(512)
            val isLowRamFlag = am?.isLowRamDevice ?: false
            val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val hw4k = probeHardware4kHevc()
            val boardHint = listOf(Build.MANUFACTURER, Build.MODEL, Build.HARDWARE, Build.BOARD)
                .joinToString(" ")
                .lowercase()
            return resolve(
                totalRamMb = totalRamMb,
                isLowRamFlag = isLowRamFlag,
                cpuCores = cpuCores,
                supportsHardware4kHevc = hw4k,
                boardHint = boardHint,
                sdkInt = Build.VERSION.SDK_INT
            )
        }

        /**
         * Pure deterministic hardware classifier (unit-tested across Blu-ray boxes, Smart TVs, and 1GB operator STBs).
         */
        fun resolve(
            totalRamMb: Int,
            isLowRamFlag: Boolean,
            cpuCores: Int,
            supportsHardware4kHevc: Boolean,
            boardHint: String,
            sdkInt: Int
        ): TvHardwareProfile {
            val isDedicatedMediaPlayer = boardHint.contains("realtek") ||
                boardHint.contains("kylin") ||
                boardHint.contains("kaiboer") ||
                boardHint.contains("zidoo") ||
                boardHint.contains("dune") ||
                boardHint.contains("shield") ||
                boardHint.contains("nvidia")

            val isOperatorStb = boardHint.contains("cmcc") ||
                boardHint.contains("unicom") ||
                boardHint.contains("telecom") ||
                boardHint.contains("unt4") ||
                boardHint.contains("mgv") ||
                boardHint.contains("m301") ||
                boardHint.contains("e900") ||
                boardHint.contains("ec6108") ||
                boardHint.contains("b860")

            val tier = when {
                isLowRamFlag || totalRamMb <= 1200 || (isOperatorStb && totalRamMb < 1800) ->
                    TvDeviceTier.LOW_RAM_STB
                isDedicatedMediaPlayer || (supportsHardware4kHevc && totalRamMb >= 2800 && cpuCores >= 4) ->
                    TvDeviceTier.HIGH_END_BLURAY
                else ->
                    TvDeviceTier.STANDARD_TV
            }

            val ramLabel = "%.1fGB".format(totalRamMb / 1024.0)
            val decodeLabel = if (supportsHardware4kHevc) "4K HEVC 硬解" else "1080P 硬解"
            val summary = "${tier.displayName} · $ramLabel · ${cpuCores}核 · $decodeLabel"

            return when (tier) {
                TvDeviceTier.HIGH_END_BLURAY -> TvHardwareProfile(
                    tier = tier,
                    totalRamMb = totalRamMb,
                    cpuCores = cpuCores,
                    supportsHardware4kHevc = supportsHardware4kHevc,
                    vodTargetBufferBytes = 64 * 1024 * 1024,
                    vodMinBufferMs = 30_000,
                    vodMaxBufferMs = 150_000,
                    liveMinBufferMs = 2_000,
                    liveMaxBufferMs = 10_000,
                    livePlaybackBufferMs = 200,
                    liveRebufferMs = 1_000,
                    forceHighestSupportedBitrate = true,
                    maxVideoHeight = Int.MAX_VALUE,
                    enableSeamlessFrameRateSwitch = true,
                    imageCacheRamPercent = 0.20,
                    deviceSummary = summary
                )

                TvDeviceTier.STANDARD_TV -> TvHardwareProfile(
                    tier = tier,
                    totalRamMb = totalRamMb,
                    cpuCores = cpuCores,
                    supportsHardware4kHevc = supportsHardware4kHevc,
                    vodTargetBufferBytes = 32 * 1024 * 1024,
                    vodMinBufferMs = 20_000,
                    vodMaxBufferMs = 90_000,
                    liveMinBufferMs = 2_500,
                    liveMaxBufferMs = 10_000,
                    livePlaybackBufferMs = 300,
                    liveRebufferMs = 1_200,
                    forceHighestSupportedBitrate = true,
                    maxVideoHeight = if (supportsHardware4kHevc) Int.MAX_VALUE else 1080,
                    enableSeamlessFrameRateSwitch = sdkInt >= 23,
                    imageCacheRamPercent = 0.16,
                    deviceSummary = summary
                )

                TvDeviceTier.LOW_RAM_STB -> TvHardwareProfile(
                    tier = tier,
                    totalRamMb = totalRamMb,
                    cpuCores = cpuCores,
                    supportsHardware4kHevc = supportsHardware4kHevc,
                    vodTargetBufferBytes = 16 * 1024 * 1024,
                    vodMinBufferMs = 10_000,
                    vodMaxBufferMs = 30_000,
                    liveMinBufferMs = 2_500,
                    liveMaxBufferMs = 8_000,
                    livePlaybackBufferMs = 800,
                    liveRebufferMs = 2_000,
                    forceHighestSupportedBitrate = false,
                    maxVideoHeight = if (supportsHardware4kHevc) 2160 else 1080,
                    enableSeamlessFrameRateSwitch = false,
                    imageCacheRamPercent = 0.10,
                    deviceSummary = summary
                )
            }
        }

        private fun probeHardware4kHevc(): Boolean = runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                if (info.isEncoder) return@any false
                val name = info.name.lowercase()
                val isSoftware = name.startsWith("omx.google.") ||
                    name.startsWith("c2.android.") ||
                    name.contains(".sw.")
                if (isSoftware) return@any false
                info.supportedTypes.any { type ->
                    if (!type.equals("video/hevc", ignoreCase = true)) return@any false
                    val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull()
                    val vCaps = caps?.videoCapabilities ?: return@any true
                    vCaps.supportedHeights.upper >= 2000
                }
            }
        }.getOrDefault(false)
    }
}
