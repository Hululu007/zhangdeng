package com.reel.core.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Multi-source concurrent racing APK downloader with:
 * 1. First-128KB concurrent speed probe across Worker + remote-configured mirrors (winner chosen by real throughput).
 * 2. Zero-waste reuse of the probed 128KB (Range-capable winners download only remaining [128KB..end] across 4 threads;
 *    non-Range streaming winners keep the already-open HTTP stream and append directly).
 * 3. Mandatory APK package-name + signing-certificate SHA-256 verification against the currently installed app,
 *    plus optional SHA-256 file hash verification when `version.json` provides `sha256`.
 *    Any untrusted/corrupted mirror APK is immediately deleted and the next candidate source is tried.
 */
object MultiSourceApkDownloader {

    private const val PROBE_BYTES = 128 * 1024
    private const val RANGE_THREADS = 4
    private const val MIN_RANGE_SIZE_BYTES = 512 * 1024L
    private const val RACE_WINDOW_MS = 3_500L

    private class ProbeResult(
        val url: String,
        val firstChunk: ByteArray,
        val totalLength: Long,
        val supportsRange: Boolean,
        val throughputBps: Long,
        val openResponse: Response?,
        val openStream: InputStream?
    ) {
        fun closeQuietly() {
            runCatching { openStream?.close() }
            runCatching { openResponse?.close() }
        }
    }

    /**
     * Builds deduplicated candidate URLs combining primary Worker URL + remote-delivered mirrors applied to GitHub URL.
     */
    fun buildCandidateUrls(
        primaryDownloadUrl: String,
        githubDownloadUrl: String?,
        remoteMirrors: List<String>
    ): List<String> = buildList {
        val primary = primaryDownloadUrl.trim()
        if (primary.isNotBlank() && !primary.startsWith("https://github.com/", ignoreCase = true)) {
            add(primary)
        }
        val ghUrl = githubDownloadUrl?.trim()?.takeIf { it.startsWith("https://github.com/", ignoreCase = true) }
            ?: primary.takeIf { it.startsWith("https://github.com/", ignoreCase = true) }
        if (ghUrl != null) {
            for (mirror in remoteMirrors) {
                val m = mirror.trim()
                if (m.startsWith("http://", ignoreCase = true) || m.startsWith("https://", ignoreCase = true)) {
                    val full = if (m.contains("{url}")) {
                        m.replace("{url}", ghUrl)
                    } else {
                        val prefix = if (m.endsWith("/")) m else "$m/"
                        "$prefix$ghUrl"
                    }
                    add(full)
                }
            }
            add(ghUrl)
        }
    }.distinct()

    /**
     * Downloads and verifies the APK into [destApkFile].
     * Reuses [destApkFile] directly if it already exists and passes signature + SHA-256 verification.
     */
    suspend fun downloadAndVerify(
        context: Context,
        okHttpClient: OkHttpClient,
        candidateUrls: List<String>,
        destApkFile: File,
        tmpFile: File,
        userAgent: String,
        expectedSha256: String? = null,
        minFileBytes: Long = 500_000L,
        estimatedFallbackBytes: Long = 13_000_000L,
        onProgress: (Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (destApkFile.exists() && destApkFile.length() >= minFileBytes) {
            val cachedValid = runCatching {
                verifyApkIntegrity(context, destApkFile, expectedSha256)
            }.isSuccess
            if (cachedValid) {
                onProgress(100)
                return@withContext
            } else {
                destApkFile.delete()
            }
        }

        require(candidateUrls.isNotEmpty()) { "没有可用的更新下载地址" }

        val downloadClient = okHttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val remainingCandidates = candidateUrls.toMutableList()
        var lastError: Throwable? = null

        while (remainingCandidates.isNotEmpty()) {
            onProgress(0)
            val winner = raceFirst128Kb(downloadClient, remainingCandidates, userAgent)
            if (winner == null) {
                lastError = lastError ?: Exception("所有更新镜像均连接超时或不可用")
                break
            }
            remainingCandidates.remove(winner.url)
            try {
                if (tmpFile.exists()) tmpFile.delete()
                if (winner.supportsRange && winner.totalLength >= MIN_RANGE_SIZE_BYTES && winner.firstChunk.size < winner.totalLength) {
                    winner.closeQuietly()
                    downloadRemainingWithRangeThreads(
                        client = downloadClient,
                        url = winner.url,
                        userAgent = userAgent,
                        firstChunk = winner.firstChunk,
                        totalLength = winner.totalLength,
                        tmpFile = tmpFile,
                        onProgress = onProgress
                    )
                } else {
                    downloadRemainingFromOpenStream(
                        winner = winner,
                        tmpFile = tmpFile,
                        estimatedFallbackBytes = estimatedFallbackBytes,
                        onProgress = onProgress
                    )
                }
                if (tmpFile.length() < minFileBytes) {
                    error("安装包文件过小或损坏（${tmpFile.length()} 字节）")
                }
                verifyApkIntegrity(context, tmpFile, expectedSha256)
                if (destApkFile.exists()) destApkFile.delete()
                if (!tmpFile.renameTo(destApkFile)) {
                    tmpFile.copyTo(destApkFile, overwrite = true)
                    tmpFile.delete()
                }
                onProgress(100)
                return@withContext
            } catch (e: CancellationException) {
                winner.closeQuietly()
                tmpFile.delete()
                throw e
            } catch (e: Throwable) {
                winner.closeQuietly()
                tmpFile.delete()
                lastError = e
            }
        }

        throw (lastError ?: Exception("下载或校验安装包失败，请稍后重试"))
    }

    /**
     * Concurrently probes up to 4 candidate URLs by reading their first 128KB.
     * Picks the fastest finisher immediately and cancels all slower probes to minimize wasted traffic.
     */
    private suspend fun raceFirst128Kb(
        client: OkHttpClient,
        urls: List<String>,
        userAgent: String
    ): ProbeResult? = coroutineScope {
        val batch = urls.take(4)
        val activeCalls = java.util.Collections.synchronizedList(mutableListOf<Call>())
        val winnerDeferred = CompletableDeferred<ProbeResult>()
        val completedCount = AtomicInteger(0)

        val jobs = batch.map { url ->
            launch(Dispatchers.IO) {
                var resp: Response? = null
                var stream: InputStream? = null
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", userAgent)
                        .build()
                    val call = client.newCall(req)
                    activeCalls.add(call)
                    val startedAt = System.currentTimeMillis()
                    resp = call.execute()
                    if (!resp.isSuccessful) {
                        resp.close()
                        return@launch
                    }
                    val body = resp.body ?: run {
                        resp.close()
                        return@launch
                    }
                    val totalLen = body.contentLength()
                    val acceptRanges = resp.header("Accept-Ranges").orEmpty()
                    val supportsRange = acceptRanges.equals("bytes", ignoreCase = true) && totalLen >= MIN_RANGE_SIZE_BYTES
                    stream = body.byteStream()
                    val buf = ByteArray(PROBE_BYTES)
                    var readTotal = 0
                    while (readTotal < PROBE_BYTES) {
                        val n = stream.read(buf, readTotal, PROBE_BYTES - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                    val elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                    val chunk = if (readTotal == buf.size) buf else buf.copyOf(readTotal)
                    if (chunk.isEmpty()) {
                        stream.close()
                        resp.close()
                        return@launch
                    }
                    val bps = (readTotal * 1000L) / elapsedMs
                    val result = ProbeResult(
                        url = url,
                        firstChunk = chunk,
                        totalLength = totalLen,
                        supportsRange = supportsRange,
                        throughputBps = bps,
                        openResponse = if (supportsRange) null else resp,
                        openStream = if (supportsRange) null else stream
                    )
                    if (supportsRange) {
                        runCatching { stream.close() }
                        runCatching { resp.close() }
                    }
                    if (!winnerDeferred.complete(result)) {
                        result.closeQuietly()
                    }
                } catch (_: Throwable) {
                    runCatching { stream?.close() }
                    runCatching { resp?.close() }
                } finally {
                    if (completedCount.incrementAndGet() >= batch.size && !winnerDeferred.isCompleted) {
                        winnerDeferred.cancel()
                    }
                }
            }
        }

        val winner = withTimeoutOrNull(RACE_WINDOW_MS) {
            runCatching { winnerDeferred.await() }.getOrNull()
        }
        // Cancel losing probes promptly so we don't waste bandwidth
        synchronized(activeCalls) {
            activeCalls.forEach { call ->
                if (winner == null || call.request().url.toString() != winner.url || winner.supportsRange) {
                    runCatching { call.cancel() }
                }
            }
        }
        jobs.forEach { it.cancel() }
        winner
    }

    /**
     * Reuses [firstChunk] at offset 0 and fetches remaining bytes [firstChunk.size .. totalLength - 1]
     * using 4 concurrent HTTP Range threads written directly into [tmpFile].
     */
    private suspend fun downloadRemainingWithRangeThreads(
        client: OkHttpClient,
        url: String,
        userAgent: String,
        firstChunk: ByteArray,
        totalLength: Long,
        tmpFile: File,
        onProgress: (Int) -> Unit
    ) = coroutineScope {
        RandomAccessFile(tmpFile, "rw").use { raf ->
            raf.setLength(totalLength)
            raf.seek(0L)
            raf.write(firstChunk)
        }
        val downloaded = AtomicLong(firstChunk.size.toLong())
        val lastPct = AtomicInteger(((firstChunk.size * 100L) / totalLength).toInt().coerceIn(1, 99))
        onProgress(lastPct.get())

        val remainStart = firstChunk.size.toLong()
        val remainBytes = totalLength - remainStart
        val partCount = RANGE_THREADS.coerceAtMost((remainBytes / (128 * 1024L)).toInt().coerceAtLeast(1))
        val partSize = remainBytes / partCount

        val tasks = (0 until partCount).map { idx ->
            val start = remainStart + idx * partSize
            val end = if (idx == partCount - 1) totalLength - 1L else (start + partSize - 1L)
            async(Dispatchers.IO) {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", userAgent)
                    .header("Range", "bytes=$start-$end")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code != 206 && !resp.isSuccessful) {
                        error("分片下载失败 HTTP ${resp.code}")
                    }
                    val body = resp.body ?: error("分片响应为空")
                    body.byteStream().use { input ->
                        RandomAccessFile(tmpFile, "rw").use { raf ->
                            raf.seek(start)
                            val buf = ByteArray(16 * 1024)
                            var written = 0L
                            val expectedLen = end - start + 1L
                            while (written < expectedLen) {
                                val toRead = buf.size.toLong().coerceAtMost(expectedLen - written).toInt()
                                val n = input.read(buf, 0, toRead)
                                if (n <= 0) break
                                raf.write(buf, 0, n)
                                written += n
                                val cur = downloaded.addAndGet(n.toLong())
                                val pct = ((cur * 100L) / totalLength).toInt().coerceIn(1, 99)
                                val prev = lastPct.get()
                                if (pct > prev && lastPct.compareAndSet(prev, pct)) {
                                    onProgress(pct)
                                }
                            }
                            if (written != expectedLen) {
                                error("分片下载不完整（$written / $expectedLen）")
                            }
                        }
                    }
                }
            }
        }
        tasks.awaitAll()
    }

    /**
     * Reuses [winner.firstChunk] and continues draining [winner.openStream] without re-requesting.
     */
    private fun downloadRemainingFromOpenStream(
        winner: ProbeResult,
        tmpFile: File,
        estimatedFallbackBytes: Long,
        onProgress: (Int) -> Unit
    ) {
        val stream = winner.openStream ?: error("流已关闭")
        val total = winner.totalLength
        val effectiveTotal = if (total > 0L) total else estimatedFallbackBytes
        val startedAt = System.currentTimeMillis()
        tmpFile.outputStream().use { out ->
            out.write(winner.firstChunk)
            var downloaded = winner.firstChunk.size.toLong()
            var lastPct = if (total > 0L) {
                ((downloaded * 100L) / effectiveTotal).toInt().coerceIn(1, 99)
            } else {
                ((downloaded * 95L) / effectiveTotal).toInt().coerceIn(1, 95)
            }
            onProgress(lastPct)
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                downloaded += n
                if (downloaded < 256_000L && System.currentTimeMillis() - startedAt > 10_000L) {
                    error("下载通道过慢，切换候选源")
                }
                val pct = if (total > 0L) {
                    ((downloaded * 100L) / effectiveTotal).toInt().coerceIn(1, 99)
                } else {
                    ((downloaded * 95L) / effectiveTotal).toInt().coerceIn(1, 95)
                }
                if (pct != lastPct) {
                    lastPct = pct
                    onProgress(pct)
                }
            }
        }
        winner.closeQuietly()
    }

    /**
     * Enforces mandatory APK package name + signing certificate SHA-256 verification
     * and optional file SHA-256 hash verification.
     */
    fun verifyApkIntegrity(context: Context, apkFile: File, expectedSha256: String?) {
        // 1. Verify file SHA-256 if provided by version.json
        val expected = expectedSha256?.trim()?.lowercase().orEmpty()
        if (expected.isNotBlank()) {
            val actual = computeFileSha256(apkFile)
            if (!actual.equals(expected, ignoreCase = true)) {
                error("安装包 SHA-256 校验失败（镜像文件可能被篡改）")
            }
        }

        // 2. Always verify package name & signing certificate against the currently installed app
        val pm = context.packageManager
        val installedDigests = extractSigningCertDigests(getInstalledPackageInfo(pm, context.packageName))
        val archiveInfo = getArchivePackageInfo(pm, apkFile.absolutePath)
            ?: error("无法解析安装包签名信息（文件可能损坏或被篡改）")
        if (archiveInfo.packageName != context.packageName) {
            error("安装包包名不匹配（${archiveInfo.packageName}），已拦截安装")
        }
        val apkDigests = extractSigningCertDigests(archiveInfo)
        if (installedDigests.isEmpty() || apkDigests.isEmpty() || apkDigests != installedDigests) {
            error("安装包签名校验失败（与当前应用签名不一致，已拦截）")
        }
    }

    fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(pm: PackageManager, pkg: String): PackageInfo {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return pm.getPackageInfo(pkg, flags)
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, path: String): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return pm.getPackageArchiveInfo(path, flags)
    }

    @Suppress("DEPRECATION")
    private fun extractSigningCertDigests(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
        } else {
            info.signatures
        } ?: return emptySet()
        return sigs.map { sig ->
            val md = MessageDigest.getInstance("SHA-256")
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
