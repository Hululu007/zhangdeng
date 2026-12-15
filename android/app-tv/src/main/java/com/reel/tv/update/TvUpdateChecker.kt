package com.reel.tv.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.reel.core.data.update.MultiSourceApkDownloader
import com.reel.core.database.prefs.ReelPreferences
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
    val releaseNotes: String,
    val sha256: String? = null,
    val githubDownloadUrl: String? = null,
    val mirrors: List<String> = emptyList()
)

object TvUpdateChecker {
    internal const val PRIMARY_VERSION_URL = "https://dl.chenzijian.cn/zhangdeng/version.json"
    private const val RELEASES_API = "https://api.github.com/repos/Jianzichen/zhangdeng/releases?per_page=15"

    /**
     * Parses primary Worker version.json for TV updates.
     * Supports either a nested `"tv": { ... }` object or top-level TV fields (`tag` starting with `tv-`
     * or `downloadUrl` containing `zhangdeng-tv-`). Rejects Phone APKs so TV never cross-installs Phone builds.
     */
    internal fun parsePrimaryTvVersionJson(rawJson: String, currentVersionName: String): TvReleaseInfo? {
        val root = Json.parseToJsonElement(rawJson).jsonObject
        val tvNode = root["tv"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: root
        val tag = tvNode["tag"]?.jsonPrimitive?.content?.trim().orEmpty()
        val versionName = tvNode["versionName"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { tag }
        val downloadUrl = tvNode["downloadUrl"]?.jsonPrimitive?.content?.trim().orEmpty()
        val notes = tvNode["notes"]?.jsonPrimitive?.content?.trim().orEmpty()
        val sha256 = tvNode["sha256"]?.jsonPrimitive?.content?.trim()?.takeIf(String::isNotBlank)
        val mirrors = parseMirrors(tvNode["mirrors"] ?: root["mirrors"])
        if (versionName.isBlank() || downloadUrl.isBlank()) {
            error("Worker version.json 缺少必要字段")
        }
        val isExplicitTvNode = root["tv"] != null
        val isTvRelease = isExplicitTvNode ||
            tag.startsWith("tv-", ignoreCase = true) ||
            downloadUrl.contains("zhangdeng-tv-", ignoreCase = true)
        if (!isTvRelease) {
            error("Worker 主地址当前返回非 TV 包，自动回退 TV 源")
        }
        val cleanVer = versionName.removePrefix("tv-v").removePrefix("v").removePrefix("V")
        val effectiveTag = tag.ifBlank { "tv-v$cleanVer" }
        val ghFallback = tvNode["githubDownloadUrl"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank {
            "https://github.com/Jianzichen/zhangdeng/releases/download/$effectiveTag/zhangdeng-tv-v$cleanVer-release.apk"
        }
        return if (isNewerVersion(cleanVer, currentVersionName)) {
            TvReleaseInfo(
                versionName = cleanVer,
                downloadUrl = downloadUrl,
                releaseNotes = notes,
                sha256 = sha256,
                githubDownloadUrl = ghFallback,
                mirrors = mirrors
            )
        } else {
            null
        }
    }

    private fun parseMirrors(el: kotlinx.serialization.json.JsonElement?): List<String> {
        val arr = runCatching { el?.jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { item ->
            runCatching { item.jsonPrimitive.content.trim() }.getOrNull()
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }.distinct()
    }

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

    suspend fun checkUpdate(
        client: OkHttpClient,
        currentVersionName: String,
        prefs: ReelPreferences? = null
    ): Result<TvReleaseInfo?> =
        withContext(Dispatchers.IO) {
            // 1. Primary: Cloudflare Worker version.json (5s timeout, domestic direct)
            val primaryRes = runCatching {
                val fastClient = client.newBuilder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .callTimeout(5, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
                val req = Request.Builder()
                    .url(PRIMARY_VERSION_URL)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android TV) zhangdeng-tv/$currentVersionName")
                    .build()
                fastClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Worker HTTP ${resp.code}")
                    parsePrimaryTvVersionJson(resp.body?.string().orEmpty(), currentVersionName)
                }
            }
            if (primaryRes.isSuccess) {
                primaryRes.getOrNull()?.mirrors?.takeIf { it.isNotEmpty() }?.let {
                    prefs?.saveRemoteUpdateMirrors(it)
                }
                return@withContext primaryRes
            }

            // 2. Fallback: GitHub Releases API (scans 15 releases for zhangdeng-tv-*.apk)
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
        prefs: ReelPreferences? = null,
        onProgress: (Int) -> Unit
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = resolveWritableUpdateDir(context)
            val apkFile = File(dir, "zhangdeng-tv-${release.versionName}.apk")
            val tmpFile = File(dir, "zhangdeng-tv-${release.versionName}.tmp")

            val effectiveMirrors = release.mirrors.ifEmpty { prefs?.getRemoteUpdateMirrors().orEmpty() }
            val candidateUrls = MultiSourceApkDownloader.buildCandidateUrls(
                primaryDownloadUrl = release.downloadUrl,
                githubDownloadUrl = release.githubDownloadUrl,
                remoteMirrors = effectiveMirrors
            )
            MultiSourceApkDownloader.downloadAndVerify(
                context = context,
                okHttpClient = client,
                candidateUrls = candidateUrls,
                destApkFile = apkFile,
                tmpFile = tmpFile,
                userAgent = "Mozilla/5.0 (Linux; Android TV) zhangdeng-tv-updater",
                expectedSha256 = release.sha256,
                minFileBytes = 1_000_000L,
                estimatedFallbackBytes = 13_000_000L,
                onProgress = onProgress
            )
            withContext(Dispatchers.Main) {
                launchApkInstaller(context, apkFile)
            }
        }
    }

    private fun resolveWritableUpdateDir(context: Context): File {
        val candidates = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            listOfNotNull(
                context.externalCacheDir,
                context.getExternalFilesDir(null),
                context.cacheDir
            )
        } else {
            listOf(context.cacheDir)
        }
        for (base in candidates) {
            val dir = File(base, "updates")
            val ok = runCatching {
                if (!dir.exists()) dir.mkdirs()
                if (!dir.exists() || !dir.isDirectory) return@runCatching false
                val probe = File(dir, ".write_test")
                probe.writeBytes(byteArrayOf(1))
                probe.delete()
                true
            }.getOrDefault(false)
            if (ok) return dir
        }
        return File(context.cacheDir, "updates").apply { mkdirs() }
    }

    private fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        val needsNewTask = context !is Activity
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !pm.canRequestPackageInstalls()) {
            // Many Chinese TV / projector ROMs (e.g. JMGO, Xiaomi TV, Hisense) strip ACTION_MANAGE_UNKNOWN_APP_SOURCES.
            // Only redirect if the settings Activity actually exists; otherwise proceed directly to PackageInstaller.
            val perAppIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val genericIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val resolvedSettings = when {
                perAppIntent.resolveActivity(pm) != null -> perAppIntent
                genericIntent.resolveActivity(pm) != null -> genericIntent
                else -> null
            }
            if (resolvedSettings != null) {
                val opened = runCatching { context.startActivity(resolvedSettings) }.isSuccess
                if (opened) return false
            }
        }
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        } else {
            // Ensure Android 5/6 PackageInstaller can traverse internal cache dirs if externalCacheDir was unwritable
            apkFile.parentFile?.setExecutable(true, false)
            apkFile.parentFile?.setReadable(true, false)
            apkFile.parentFile?.parentFile?.setExecutable(true, false)
            apkFile.setReadable(true, false)
            Uri.fromFile(apkFile)
        }
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { context.startActivity(viewIntent) }.isSuccess
        if (!launched) {
            @Suppress("DEPRECATION")
            val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
        }
        return true
    }
}
