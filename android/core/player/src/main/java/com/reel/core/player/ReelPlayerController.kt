package com.reel.core.player

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import okhttp3.Call
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

data class VodPlaybackOptions(
    val prefetchEnabled: Boolean = true
)

class ReelPlayerController(
    private val context: Context,
    private val okHttpClient: OkHttpClient
) {
    private var _exoPlayer: ExoPlayer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var activeAudioOptions: PlayerAudioOptions? = null
    private var activeVodOptions: VodPlaybackOptions = VodPlaybackOptions()
    private var activePrefetcher: HlsSegmentPrefetcher? = null
    private val rebufferMonitor = RebufferFailoverMonitor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var rebufferCheckRunnable: Runnable? = null
    private var isWarmLivePlayer: Boolean = false
    private var warmLiveAudioOptions: PlayerAudioOptions? = null
    private var liveListener: Player.Listener? = null
    @Volatile private var liveRequestHeaders: Map<String, String> = emptyMap()
    private val hardwareProfile: TvHardwareProfile by lazy { TvHardwareProfile.detect(context) }

    // Dedicated live-TV OkHttp client: shares ConnectionPool with okHttpClient, skips dead IPv6 DNS on IPv4-only boxes,
    // and uses a snappy 5s connect timeout so dead relays fail fast.
    private val fastLiveHttpClient: OkHttpClient by lazy {
        val hasGlobalIpv6 = detectGlobalIpv6()
        okHttpClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val all = Dns.SYSTEM.lookup(hostname)
                    if (hasGlobalIpv6) return all
                    val ipv4 = all.filterIsInstance<Inet4Address>()
                    return if (ipv4.isNotEmpty()) ipv4 else all
                }
            })
            .build()
    }

    /**
     * Lightweight background DNS + TCP/TLS pre-warm for adjacent live channels (prev/next).
     * Must be called from Dispatchers.IO.
     */
    fun prewarmLiveUrl(rawUrl: String) {
        if (rawUrl.isBlank()) return
        runCatching {
            val extracted = HeaderExtractor.extract(rawUrl)
            val req = Request.Builder()
                .url(extracted.cleanUrl)
                .head()
                .header("User-Agent", extracted.headers["User-Agent"] ?: "okhttp/3.15")
                .build()
            fastLiveHttpClient.newCall(req).execute().close()
        }
    }

    private fun detectGlobalIpv6(): Boolean = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { nif ->
            nif.isUp && !nif.isLoopback && nif.inetAddresses.toList().any { addr ->
                addr is Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress
            }
        }
    }.getOrDefault(false)

    @OptIn(UnstableApi::class)
    private fun createAdaptiveTrackSelector(): DefaultTrackSelector {
        val profile = hardwareProfile
        return DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setForceHighestSupportedBitrate(profile.forceHighestSupportedBitrate)
                .apply {
                    if (profile.maxVideoHeight < Int.MAX_VALUE) {
                        setMaxVideoSize(Int.MAX_VALUE, profile.maxVideoHeight)
                    }
                }
                .build()
        }
    }

    val exoPlayer: ExoPlayer
        get() = _exoPlayer ?: createPlayer(emptyMap(), null).also { _exoPlayer = it }

    @OptIn(UnstableApi::class)
    private fun createPlayer(
        headers: Map<String, String>,
        audioOptions: PlayerAudioOptions?
    ): ExoPlayer {
        val uaEntry = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
        val otherHeaders = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        val upstreamFactory = OkHttpDataSource.Factory(okHttpClient)
            .apply {
                uaEntry?.value?.takeIf(String::isNotBlank)?.let { setUserAgent(it) }
                if (otherHeaders.isNotEmpty()) setDefaultRequestProperties(otherHeaders)
            }
        val profile = hardwareProfile
        closeActivePrefetcher()
        val dataSourceFactory = if (activeVodOptions.prefetchEnabled) {
            val (cacheBytes, concurrency, ahead) = when {
                audioOptions == null && profile.totalRamMb >= 3000 -> Triple(24 * 1024 * 1024, 3, 4)
                audioOptions == null -> Triple(12 * 1024 * 1024, 2, 3)
                profile.tier == TvDeviceTier.HIGH_END_BLURAY -> Triple(20 * 1024 * 1024, 3, 4)
                profile.tier == TvDeviceTier.STANDARD_TV -> Triple(12 * 1024 * 1024, 3, 3)
                else -> Triple(6 * 1024 * 1024, 2, 2)
            }
            val prefetcher = HlsSegmentPrefetcher(
                okHttpClient = okHttpClient,
                headers = headers,
                maxCacheBytes = cacheBytes,
                concurrency = concurrency,
                prefetchAhead = ahead
            )
            activePrefetcher = prefetcher
            HlsPrefetchDataSource.Factory(upstreamFactory, prefetcher)
        } else {
            upstreamFactory
        }

        // Phone / Pad VOD path (audioOptions == null): RAM-tiered ahead buffer to absorb peak-hour jitter
        if (audioOptions == null) {
            val isHighRamMobile = profile.totalRamMb >= 3000
            val phoneLoadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ if (isHighRamMobile) 30_000 else 20_000,
                    /* maxBufferMs = */ if (isHighRamMobile) 150_000 else 90_000,
                    /* bufferForPlaybackMs = */ 1_500,
                    /* bufferForPlaybackAfterRebufferMs = */ 3_000
                )
                .setBackBuffer(if (isHighRamMobile) 15_000 else 10_000, /* retainBackBufferFromKeyframe = */ false)
                .setTargetBufferBytes(if (isHighRamMobile) 64 * 1024 * 1024 else 32 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
            return ExoPlayer.Builder(context)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .setLoadControl(phoneLoadControl)
                .build()
        }

        // Adaptive TV VOD buffer scaled by device hardware tier (64MB Blu-ray / 32MB Smart TV / 16MB Operator STB)
        val backBufferMs = if (profile.tier == TvDeviceTier.LOW_RAM_STB) 0 else 10_000
        val cinemaLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ profile.vodMinBufferMs,
                /* maxBufferMs = */ profile.vodMaxBufferMs,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000
            )
            .setBackBuffer(backBufferMs, /* retainBackBufferFromKeyframe = */ false)
            .setTargetBufferBytes(profile.vodTargetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val builder = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    // Keep AudioTrack playback params off when HDMI bitstream passthrough is enabled on legacy TV boxes
                    .setEnableAudioTrackPlaybackParams(if (audioOptions.passthroughEnabled) false else enableAudioTrackPlaybackParams)
                if (!audioOptions.passthroughEnabled) {
                    builder.setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                }
                return builder.build()
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setTrackSelector(createAdaptiveTrackSelector())
            .setLoadControl(cinemaLoadControl)
            .setAudioAttributes(audioAttributes, true)
            .build()
            .apply {
                if (profile.enableSeamlessFrameRateSwitch) {
                    videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                }
            }
    }

    fun configureAudioOptions(options: PlayerAudioOptions?) {
        activeAudioOptions = options
    }

    fun configureVodOptions(options: VodPlaybackOptions) {
        activeVodOptions = options
    }

    private fun closeActivePrefetcher() {
        activePrefetcher?.close()
        activePrefetcher = null
    }

    private fun stopRebufferWatcher() {
        rebufferCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        rebufferCheckRunnable = null
        rebufferMonitor.reset()
    }

    @OptIn(UnstableApi::class)
    private fun createWarmLivePlayer(audioOptions: PlayerAudioOptions?): ExoPlayer {
        val dynamicCallFactory = Call.Factory { req ->
            val headers = liveRequestHeaders
            val rb = req.newBuilder()
            headers.forEach { (k, v) ->
                if (v.isNotBlank()) rb.header(k, v)
            }
            fastLiveHttpClient.newCall(rb.build())
        }
        val dataSourceFactory = OkHttpDataSource.Factory(dynamicCallFactory)

        // Adaptive live TV fast-start buffer tuned per device tier
        val profile = hardwareProfile
        val fastLiveLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ profile.liveMinBufferMs,
                /* maxBufferMs = */ profile.liveMaxBufferMs,
                /* bufferForPlaybackMs = */ profile.livePlaybackBufferMs,
                /* bufferForPlaybackAfterRebufferMs = */ profile.liveRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val builder = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(if (audioOptions?.passthroughEnabled != false) false else enableAudioTrackPlaybackParams)
                if (audioOptions?.passthroughEnabled == false) {
                    builder.setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                }
                return builder.build()
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setTrackSelector(createAdaptiveTrackSelector())
            .setLoadControl(fastLiveLoadControl)
            .setAudioAttributes(audioAttributes, true)
            .build()
            .apply {
                if (profile.enableSeamlessFrameRateSwitch) {
                    videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                }
            }
    }

    /**
     * Fast live-TV channel switching: reuses the warm ExoPlayer, hardware MediaCodec, Surface,
     * and OkHttp connection pool instead of tearing down & recreating ExoPlayer on every zap.
     */
    @OptIn(UnstableApi::class)
    fun playLiveFast(
        request: MediaRequest,
        onReady: ((firstFrameMs: Long) -> Unit)? = null,
        onVideoSpecChanged: ((String) -> Unit)? = null,
        onError: ((PlaybackException) -> Unit)? = null
    ): ExoPlayer {
        stopRebufferWatcher()
        closeActivePrefetcher()
        val audioOptions = activeAudioOptions
        liveRequestHeaders = request.headers

        val player = if (_exoPlayer != null && isWarmLivePlayer && warmLiveAudioOptions == audioOptions) {
            _exoPlayer!!
        } else {
            releaseLoudnessEnhancer()
            _exoPlayer?.release()
            createWarmLivePlayer(audioOptions).also {
                _exoPlayer = it
                isWarmLivePlayer = true
                warmLiveAudioOptions = audioOptions
            }
        }

        liveListener?.let { player.removeListener(it) }
        var retriedAsHls = false
        var reportedReady = false
        val startMs = android.os.SystemClock.elapsedRealtime()

        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && !reportedReady) {
                    reportedReady = true
                    if (audioOptions?.voiceEnhanceEnabled == true && !isCurrentAudioBitstream()) {
                        setVoiceEnhance(true)
                    }
                    val elapsed = (android.os.SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                    onReady?.invoke(elapsed)
                    currentVideoSpecBadge().takeIf(String::isNotBlank)?.let { onVideoSpecChanged?.invoke(it) }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0) {
                    currentVideoSpecBadge().takeIf(String::isNotBlank)?.let { onVideoSpecChanged?.invoke(it) }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val isContainerError = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                if (!retriedAsHls && isContainerError) {
                    retriedAsHls = true
                    val hlsItem = Media3Item.Builder()
                        .setUri(request.cleanUrl)
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()
                    player.setMediaItem(hlsItem)
                    player.playWhenReady = true
                    player.prepare()
                    return
                }
                onError?.invoke(error)
            }
        }
        liveListener = listener
        player.addListener(listener)

        val itemBuilder = Media3Item.Builder().setUri(request.cleanUrl)
        if (request.cleanUrl.contains("m3u8", ignoreCase = true)) {
            itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        player.setMediaItem(itemBuilder.build(), /* resetPosition = */ true)
        player.playWhenReady = true
        player.prepare()
        return player
    }

    @OptIn(UnstableApi::class)
    fun play(
        request: MediaRequest,
        startPositionMs: Long = 0L,
        onReady: ((firstFrameMs: Long) -> Unit)? = null,
        onError: ((PlaybackException) -> Unit)? = null,
        onSevereRebuffer: ((reason: String) -> Unit)? = null
    ): ExoPlayer {
        val audioOptions = activeAudioOptions
        stopRebufferWatcher()
        releaseLoudnessEnhancer()
        liveListener = null
        isWarmLivePlayer = false
        warmLiveAudioOptions = null
        _exoPlayer?.release()
        val player = createPlayer(request.headers, audioOptions)
        _exoPlayer = player
        var retriedAsHls = false
        var reportedReady = false
        val startMs = android.os.SystemClock.elapsedRealtime()

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val now = android.os.SystemClock.elapsedRealtime()
                when (playbackState) {
                    Player.STATE_READY -> {
                        rebufferMonitor.onPlaybackReady(now)
                        if (!reportedReady) {
                            reportedReady = true
                            if (audioOptions?.voiceEnhanceEnabled == true && !isCurrentAudioBitstream()) {
                                setVoiceEnhance(true)
                            }
                            val elapsed = (now - startMs).coerceAtLeast(1L)
                            onReady?.invoke(elapsed)
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        rebufferMonitor.onBufferingStarted(now, player.playWhenReady)
                    }
                    Player.STATE_ENDED, Player.STATE_IDLE -> {
                        rebufferMonitor.onPausedOrEnded()
                    }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) {
                    rebufferMonitor.onPausedOrEnded()
                } else if (player.playbackState == Player.STATE_BUFFERING) {
                    rebufferMonitor.onBufferingStarted(android.os.SystemClock.elapsedRealtime(), true)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                stopRebufferWatcher()
                // Auto-retry as HLS once when CDN omits .m3u8 extension from URL
                val isContainerError = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                if (!retriedAsHls && isContainerError) {
                    retriedAsHls = true
                    val hlsItem = Media3Item.Builder()
                        .setUri(request.cleanUrl)
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()
                    player.setMediaItem(hlsItem)
                    if (startPositionMs > 0L) player.seekTo(startPositionMs)
                    player.playWhenReady = true
                    player.prepare()
                    return
                }
                onError?.invoke(error)
            }
        })

        if (onSevereRebuffer != null) {
            val watcher = object : Runnable {
                override fun run() {
                    if (_exoPlayer !== player) return
                    val now = android.os.SystemClock.elapsedRealtime()
                    val reason = rebufferMonitor.checkTrigger(now, player.playWhenReady)
                    if (reason != null) {
                        stopRebufferWatcher()
                        onSevereRebuffer.invoke(reason)
                    } else {
                        mainHandler.postDelayed(this, 1_000L)
                    }
                }
            }
            rebufferCheckRunnable = watcher
            mainHandler.postDelayed(watcher, 1_000L)
        }

        val itemBuilder = Media3Item.Builder().setUri(request.cleanUrl)
        if (request.cleanUrl.contains("m3u8", ignoreCase = true)) {
            itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        player.setMediaItem(itemBuilder.build())
        if (startPositionMs > 0L) player.seekTo(startPositionMs)
        player.playWhenReady = true
        player.prepare()
        return player
    }

    fun setSpeed(speed: Float) {
        _exoPlayer?.setPlaybackSpeed(speed)
    }

    fun togglePlayPause(): Boolean {
        val p = _exoPlayer ?: return false
        if (p.isPlaying) p.pause() else p.play()
        return p.isPlaying
    }

    fun seekTo(positionMs: Long) {
        rebufferMonitor.onUserSeek(android.os.SystemClock.elapsedRealtime())
        _exoPlayer?.seekTo(positionMs.coerceAtLeast(0L))
    }

    fun currentPositionMs(): Long = _exoPlayer?.currentPosition ?: 0L
    fun durationMs(): Long = _exoPlayer?.duration?.coerceAtLeast(0L) ?: 0L

    fun isCurrentStreamLive(): Boolean {
        val p = _exoPlayer ?: return false
        return isLiveStream(
            isCurrentMediaItemLive = p.isCurrentMediaItemLive,
            isCurrentMediaItemDynamic = p.isCurrentMediaItemDynamic,
            playbackState = p.playbackState,
            durationMs = p.duration
        )
    }

    @OptIn(UnstableApi::class)
    fun setVoiceEnhance(enabled: Boolean) {
        val p = _exoPlayer ?: return
        if (!enabled) {
            releaseLoudnessEnhancer()
            return
        }
        val sessionId = p.audioSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) return
        runCatching {
            releaseLoudnessEnhancer()
            loudnessEnhancer = LoudnessEnhancer(sessionId).apply {
                setTargetGain(450) // +4.5 dB dialogue lift
                this.enabled = true
            }
        }
    }

    fun getAudioTracks(): List<AudioTrackInfo> {
        val p = _exoPlayer ?: return emptyList()
        val passthrough = activeAudioOptions?.passthroughEnabled == true
        val result = mutableListOf<AudioTrackInfo>()
        p.currentTracks.groups.forEachIndexed { groupIdx, group ->
            if (group.type != C.TRACK_TYPE_AUDIO) return@forEachIndexed
            for (trackIdx in 0 until group.length) {
                val format = group.getTrackFormat(trackIdx)
                val badge = TvAudioCapabilities.formatAudioBadge(
                    mimeType = format.sampleMimeType,
                    channelCount = format.channelCount,
                    passthrough = passthrough
                )
                val lang = format.language?.takeIf { it.isNotBlank() && it != "und" }
                val label = listOfNotNull(format.label?.takeIf(String::isNotBlank), lang)
                    .joinToString(" · ")
                    .ifBlank { "音轨 ${result.size + 1}" }
                result += AudioTrackInfo(
                    groupIndex = groupIdx,
                    trackIndex = trackIdx,
                    label = label,
                    codecBadge = badge,
                    channels = format.channelCount.coerceAtLeast(0),
                    isSelected = group.isTrackSelected(trackIdx),
                    isPassthroughActive = passthrough && TvAudioCapabilities.isSurroundOrPassthroughCodec(format.sampleMimeType)
                )
            }
        }
        return result
    }

    fun selectAudioTrack(groupIndex: Int, trackIndex: Int) {
        val p = _exoPlayer ?: return
        val group = p.currentTracks.groups.getOrNull(groupIndex) ?: return
        if (trackIndex !in 0 until group.length) return
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex)))
            .build()
    }

    fun currentAudioBadge(): String {
        val selected = getAudioTracks().firstOrNull { it.isSelected }
        return selected?.codecBadge.orEmpty()
    }

    private fun isCurrentAudioBitstream(): Boolean {
        val badge = currentAudioBadge().uppercase()
        return badge.contains("DOLBY") || badge.contains("ATMOS") || badge.contains("DD") ||
            badge.contains("DTS") || badge.contains("TRUEHD")
    }

    /**
     * Real-time hardware decode & stream spec badge for TV HUD (e.g. "4K · HEVC · HDR10 · 24fps · 硬解").
     */
    @OptIn(UnstableApi::class)
    fun currentVideoSpecBadge(): String {
        val fmt = _exoPlayer?.videoFormat ?: return ""
        val height = fmt.height
        val res = when {
            height >= 2000 -> "4K"
            height >= 1000 -> "1080P"
            height >= 700 -> "720P"
            height > 0 -> "${height}P"
            else -> null
        }
        val codec = when (fmt.sampleMimeType) {
            MimeTypes.VIDEO_H265 -> "HEVC"
            MimeTypes.VIDEO_H264 -> "H.264"
            MimeTypes.VIDEO_VP9 -> "VP9"
            MimeTypes.VIDEO_AV1 -> "AV1"
            MimeTypes.VIDEO_MPEG2 -> "MPEG2"
            else -> null
        }
        val hdr = when (fmt.colorInfo?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10"
            C.COLOR_TRANSFER_HLG -> "HLG"
            else -> null
        }
        val fps = fmt.frameRate.takeIf { it > 1f }?.let { "${kotlin.math.round(it).toInt()}fps" }
        return listOfNotNull(res, codec, hdr, fps, "硬解").joinToString(" · ")
    }

    private fun releaseLoudnessEnhancer() {
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
    }

    fun release() {
        stopRebufferWatcher()
        closeActivePrefetcher()
        releaseLoudnessEnhancer()
        liveListener = null
        isWarmLivePlayer = false
        warmLiveAudioOptions = null
        runCatching {
            _exoPlayer?.stop()
            _exoPlayer?.clearVideoSurface()
        }
        _exoPlayer?.release()
        _exoPlayer = null
        activeAudioOptions = null
    }

    companion object {
        fun isLiveStream(
            isCurrentMediaItemLive: Boolean,
            isCurrentMediaItemDynamic: Boolean,
            playbackState: Int,
            durationMs: Long
        ): Boolean {
            if (playbackState != Player.STATE_READY) return false
            return isCurrentMediaItemLive ||
                isCurrentMediaItemDynamic ||
                durationMs == androidx.media3.common.C.TIME_UNSET ||
                durationMs <= 0L
        }

        @OptIn(UnstableApi::class)
        fun formatPlaybackError(err: PlaybackException): String {
            val causes = generateSequence(err as Throwable) { it.cause }.toList()
            val httpErr = causes.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()
            if (httpErr != null) {
                val host = httpErr.dataSpec.uri.host.orEmpty()
                return "HTTP ${httpErr.responseCode}${if (host.isNotBlank()) " · $host" else ""}"
            }
            val root = causes.lastOrNull()
            val msg = root?.message.orEmpty()
            return when {
                msg.contains("ENETUNREACH", ignoreCase = true) || msg.contains("Network is unreachable", ignoreCase = true) ->
                    "网络不可达（可能是 IPv6 源，当前电视无 IPv6）"
                root is java.net.UnknownHostException -> "域名无法解析（源已失效）"
                root is java.net.SocketTimeoutException -> "连接超时（源无响应）"
                root is javax.net.ssl.SSLException -> "HTTPS 握手失败"
                root is java.net.ConnectException -> "源服务器拒绝连接"
                else -> err.errorCodeName
            }
        }
    }
}
