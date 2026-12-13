package com.reel.phone.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class AppUpdateInfo(
    val latestVersion: String,
    val downloadUrl: String,
    val releaseNotes: String = ""
)

@Singleton
class AppUpdateChecker @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    companion object {
        private const val REPO = "Jianzichen/zhangdeng"
        internal const val PRIMARY_VERSION_URL = "https://dl.chenzijian.cn/zhangdeng/version.json"
        private const val API_RELEASES_URL = "https://api.github.com/repos/$REPO/releases?per_page=15"
        private const val WEB_LATEST_URL = "https://github.com/$REPO/releases/latest"
        const val RELEASES_PAGE_URL = "https://github.com/$REPO/releases"
    }

    /**
     * Resilient multi-strategy update check:
     * 1) Primary: Cloudflare Worker version.json (dl.chenzijian.cn, 5s timeout, domestic direct)
     * 2) Fallback 1: GitHub REST API full releases list (scans up to 15 releases, skips tv-* tags & TV APKs)
     * 3) Fallback 2: github.com/releases/latest 302 Location redirect (zero API rate limit)
     */
    suspend fun checkLatest(currentVersion: String): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        val primaryRes = runCatching { fetchFromPrimaryWorker(currentVersion) }
        if (primaryRes.isSuccess) return@withContext primaryRes

        val apiRes = runCatching { fetchFromGitHubApi(currentVersion) }
        if (apiRes.isSuccess) return@withContext apiRes

        val redirectRes = runCatching { fetchFromWebRedirect(currentVersion) }
        if (redirectRes.isSuccess) return@withContext redirectRes

        Result.failure(
            primaryRes.exceptionOrNull()
                ?: apiRes.exceptionOrNull()
                ?: redirectRes.exceptionOrNull()
                ?: Exception("网络不可用")
        )
    }

    private fun fetchFromPrimaryWorker(currentVersion: String): AppUpdateInfo? {
        val fastClient = okHttpClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        val req = Request.Builder()
            .url(PRIMARY_VERSION_URL)
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) zhangdeng/$currentVersion")
            .build()
        fastClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Worker HTTP ${resp.code}")
            val raw = resp.body?.string().orEmpty()
            return parsePrimaryVersionJson(raw, currentVersion)
        }
    }

    internal fun parsePrimaryVersionJson(rawJson: String, currentVersion: String): AppUpdateInfo? {
        val obj = JSONObject(rawJson)
        val tag = obj.optString("tag", "").trim()
        val ver = obj.optString("versionName", "").trim().ifBlank { tag }
        val dlUrl = obj.optString("downloadUrl", "").trim()
        val notes = obj.optString("notes", "").trim()
        if (ver.isBlank() || dlUrl.isBlank()) error("Worker version.json 缺少必要字段")
        // Never cross-install a TV APK on Phone/Pad
        if (tag.startsWith("tv-", ignoreCase = true) || dlUrl.contains("zhangdeng-tv-", ignoreCase = true)) {
            error("Worker 返回的是 TV 安装包，跳过并回退")
        }
        return buildUpdateIfNewer(tag = ver, apkUrl = dlUrl, notes = notes, currentVersion = currentVersion)
    }

    private fun fetchFromGitHubApi(currentVersion: String): AppUpdateInfo? {
        val req = Request.Builder()
            .url(API_RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) zhangdeng/$currentVersion")
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("API HTTP ${resp.code}")
            val arr = JSONArray(resp.body?.string().orEmpty())
            for (rIdx in 0 until arr.length()) {
                val obj = arr.optJSONObject(rIdx) ?: continue
                if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) continue
                val tag = obj.optString("tag_name", "").trim()
                if (tag.isBlank() || tag.startsWith("tv-", ignoreCase = true)) continue

                val assets = obj.optJSONArray("assets") ?: continue
                var apkUrl = ""
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (!name.startsWith("zhangdeng-tv-", ignoreCase = true) &&
                        name.endsWith(".apk", ignoreCase = true)
                    ) {
                        val dl = a.optString("browser_download_url", "")
                        if (dl.isNotBlank()) {
                            apkUrl = dl
                            break
                        }
                    }
                }
                if (apkUrl.isBlank()) continue
                val notes = obj.optString("body", "").trim()
                return buildUpdateIfNewer(tag, apkUrl, notes, currentVersion)
            }
            return null
        }
    }

    /**
     * Bypasses api.github.com 60/hr IP rate limits by inspecting the 302 Location header.
     */
    private fun fetchFromWebRedirect(currentVersion: String): AppUpdateInfo? {
        val noRedirectClient = okHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val req = Request.Builder()
            .url(WEB_LATEST_URL)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .build()
        val resolvedUrl = noRedirectClient.newCall(req).execute().use { resp ->
            val loc = resp.header("Location")
            if (!loc.isNullOrBlank()) {
                loc
            } else if (resp.isSuccessful) {
                resp.request.url.toString()
            } else {
                error("Web HTTP ${resp.code}")
            }
        }
        val tag = Regex("/releases/tag/([^/?#]+)").find(resolvedUrl)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (tag.isBlank() || tag.startsWith("tv-", ignoreCase = true)) return null
        val ver = tag.removePrefix("v").removePrefix("V")
        val directApkUrl = "https://github.com/$REPO/releases/download/$tag/zhangdeng-v$ver-release.apk"
        return buildUpdateIfNewer(
            tag = tag,
            apkUrl = directApkUrl,
            notes = "点击下方按钮直接在应用内下载并安装 v$ver。",
            currentVersion = currentVersion
        )
    }

    /**
     * Downloads the APK directly inside the app (with automatic domestic GitHub mirror fallback)
     * and invokes Android's package installer via FileProvider without jumping to a browser.
     *
     * Returns `true` if the system package installer was launched directly, or `false` if the user
     * was redirected to grant "Install unknown apps" permission first (APK stays cached locally).
     */
    suspend fun downloadAndInstall(
        context: Context,
        info: AppUpdateInfo,
        onProgress: (Int) -> Unit
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(dir, "zhangdeng-v${info.latestVersion}-release.apk")
            val tmpFile = File(dir, "zhangdeng-v${info.latestVersion}.tmp")

            if (!apkFile.exists() || apkFile.length() < 500_000L) {
                val downloadClient = okHttpClient.newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()

                val candidateUrls = buildList {
                    if (info.downloadUrl.startsWith("https://github.com/", ignoreCase = true)) {
                        // Fallback GitHub URL: prefer domestic mirrors first
                        add("https://gh-proxy.org/${info.downloadUrl}")
                        add("https://gh-proxy.com/${info.downloadUrl}")
                        add("https://ghfast.top/${info.downloadUrl}")
                        add(info.downloadUrl)
                    } else {
                        // Direct Worker URL (e.g. dl.chenzijian.cn): use directly without prepending mirrors
                        add(info.downloadUrl)
                    }
                }

                var lastError: Throwable? = null
                var downloadedOk = false
                for (url in candidateUrls) {
                    try {
                        val req = Request.Builder()
                            .url(url)
                            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) zhangdeng-updater")
                            .build()
                        downloadClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) error("HTTP ${resp.code}")
                            val body = resp.body ?: error("空响应体")
                            val total = body.contentLength()
                            onProgress(0)
                            body.byteStream().use { input ->
                                tmpFile.outputStream().use { out ->
                                    val buf = ByteArray(16 * 1024)
                                    var downloaded = 0L
                                    var lastPct = -1
                                    val startedAt = System.currentTimeMillis()
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n <= 0) break
                                        out.write(buf, 0, n)
                                        downloaded += n
                                        if (downloaded < 100_000L && System.currentTimeMillis() - startedAt > 10_000L) {
                                            error("当前下载通道过慢，切换镜像")
                                        }
                                        if (total > 0L) {
                                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                            if (pct != lastPct) {
                                                lastPct = pct
                                                onProgress(pct)
                                            }
                                        }
                                    }
                                }
                            }
                            if (tmpFile.length() < 500_000L) {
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
                    throw (lastError ?: Exception("下载失败，请稍后重试"))
                }
            }

            onProgress(100)
            withContext(Dispatchers.Main) {
                launchApkInstaller(context, apkFile)
            }
        }
    }

    private fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !pm.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (permIntent.resolveActivity(pm) != null && runCatching { context.startActivity(permIntent) }.isSuccess) {
                return false
            }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(installIntent)
        return true
    }

    private fun buildUpdateIfNewer(
        tag: String,
        apkUrl: String,
        notes: String,
        currentVersion: String
    ): AppUpdateInfo? {
        val remoteVer = tag.removePrefix("v").removePrefix("V")
        if (remoteVer.isNotBlank() && compareVersions(remoteVer, currentVersion) > 0) {
            return AppUpdateInfo(
                latestVersion = remoteVer,
                downloadUrl = apkUrl,
                releaseNotes = notes
            )
        }
        return null
    }

    /**
     * Semantic version comparison (e.g. "0.2.4" > "0.2.3").
     */
    internal fun compareVersions(remote: String, current: String): Int {
        val rParts = remote.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val cParts = current.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val max = maxOf(rParts.size, cParts.size)
        for (i in 0 until max) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r != c) return r.compareTo(c)
        }
        return 0
    }
}
