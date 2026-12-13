package com.reel.tv.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class TvReleaseInfo(
    val versionName: String,
    val downloadUrl: String,
    val releaseNotes: String
)

object TvUpdateChecker {
    private const val RELEASES_API = "https://api.github.com/repos/Jianzichen/zhangdeng/releases?per_page=15"

    fun parseLatestTvRelease(rawJson: String, currentVersionName: String): TvReleaseInfo? {
        val arr = runCatching { Json.parseToJsonElement(rawJson).jsonArray }.getOrNull() ?: return null
        for (el in arr) {
            val obj = el.jsonObject
            if (obj["draft"]?.jsonPrimitive?.booleanOrNull == true) continue
            if (obj["prerelease"]?.jsonPrimitive?.booleanOrNull == true) continue
            val assets = obj["assets"]?.jsonArray ?: continue
            val tvAsset = assets.firstOrNull { asset ->
                val name = asset.jsonObject["name"]?.jsonPrimitive?.content.orEmpty()
                name.startsWith("zhangdeng-tv-", ignoreCase = true) && name.endsWith(".apk", ignoreCase = true)
            }?.jsonObject ?: continue

            val url = tvAsset["browser_download_url"]?.jsonPrimitive?.content.orEmpty()
            if (url.isBlank()) continue
            val tag = obj["tag_name"]?.jsonPrimitive?.content.orEmpty()
                .removePrefix("tv-v")
                .removePrefix("v")
            if (isNewerVersion(tag, currentVersionName)) {
                return TvReleaseInfo(
                    versionName = tag,
                    downloadUrl = url,
                    releaseNotes = obj["body"]?.jsonPrimitive?.content.orEmpty()
                )
            }
            return null
        }
        return null
    }

    internal fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = remote.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val cParts = current.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val max = maxOf(rParts.size, cParts.size)
        for (i in 0 until max) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    suspend fun checkUpdate(client: OkHttpClient, currentVersionName: String): Result<TvReleaseInfo?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url(RELEASES_API)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android TV) zhangdeng-tv/$currentVersionName")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    parseLatestTvRelease(resp.body?.string().orEmpty(), currentVersionName)
                }
            }
        }

    /**
     * Downloads the TV APK directly inside the app (with domestic GitHub mirror fallback & local reuse)
     * and launches the system package installer on Main thread:
     * - API 24+: FileProvider content:// URI (+ API 26+ unknown-app permission check)
     * - API 21-23 (e.g. Android 6.0.1 Blu-ray players): world-readable external cache file:// URI
     *
     * Returns `true` if installer launched, `false` if redirected to grant install permission first.
     */
    suspend fun downloadAndInstall(
        context: Context,
        client: OkHttpClient,
        release: TvReleaseInfo,
        onProgress: (Int) -> Unit
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val baseDir = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                context.externalCacheDir ?: context.cacheDir
            } else {
                context.cacheDir
            }
            val dir = File(baseDir, "updates").apply { mkdirs() }
            val apkFile = File(dir, "zhangdeng-tv-${release.versionName}.apk")
            val tmpFile = File(dir, "zhangdeng-tv-${release.versionName}.tmp")

            if (!apkFile.exists() || apkFile.length() < 1_000_000L) {
                val downloadClient = client.newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()

                // Prefer fast domestic GitHub mirrors first so TV boxes in mainland China don't hang 60s+ on github.com
                val candidateUrls = buildList {
                    if (release.downloadUrl.startsWith("https://github.com/")) {
                        add("https://gh-proxy.org/${release.downloadUrl}")
                        add("https://gh-proxy.com/${release.downloadUrl}")
                        add("https://ghfast.top/${release.downloadUrl}")
                    }
                    add(release.downloadUrl)
                }

                var lastError: Throwable? = null
                var downloadedOk = false
                for (url in candidateUrls) {
                    try {
                        val req = Request.Builder()
                            .url(url)
                            .header("User-Agent", "Mozilla/5.0 (Linux; Android TV) zhangdeng-tv-updater")
                            .build()
                        downloadClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) error("下载失败 HTTP ${resp.code}")
                            val body = resp.body ?: error("空响应体")
                            val total = body.contentLength()
                            onProgress(0)
                            body.byteStream().use { input ->
                                tmpFile.outputStream().use { out ->
                                    val buf = ByteArray(16 * 1024)
                                    var downloaded = 0L
                                    var lastPct = -1
                                    val startedAt = System.currentTimeMillis()
                                    val effectiveTotal = if (total > 0L) total else 13_000_000L
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n <= 0) break
                                        out.write(buf, 0, n)
                                        downloaded += n
                                        if (downloaded < 100_000L && System.currentTimeMillis() - startedAt > 10_000L) {
                                            error("当前下载通道过慢，切换镜像")
                                        }
                                        val pct = if (total > 0L) {
                                            ((downloaded * 100) / effectiveTotal).toInt().coerceIn(1, 99)
                                        } else {
                                            ((downloaded * 95) / effectiveTotal).toInt().coerceIn(1, 95)
                                        }
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            onProgress(pct)
                                        }
                                    }
                                }
                            }
                            if (tmpFile.length() < 1_000_000L) {
                                error("安装包文件异常")
                            }
                        }
                        if (apkFile.exists()) apkFile.delete()
                        tmpFile.renameTo(apkFile)
                        downloadedOk = true
                        break
                    } catch (e: Throwable) {
                        lastError = e
                        tmpFile.delete()
                    }
                }
                if (!downloadedOk) {
                    throw (lastError ?: Exception("下载失败，请检查网络连接"))
                }
            }

            onProgress(100)
            withContext(Dispatchers.Main) {
                launchApkInstaller(context, apkFile)
            }
        }
    }

    private fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        val needsNewTask = context !is Activity
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(permIntent)
            return false
        }
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        } else {
            apkFile.setReadable(true, false)
            Uri.fromFile(apkFile)
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }
}
