package com.reel.core.metadata

import com.reel.core.model.ExternalRatings
import com.reel.core.model.MediaItem
import com.reel.core.model.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DoubanClient @Inject constructor(
    private val client: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        const val REFERER = "https://movie.douban.com/"

        fun upgradePosterUrl(url: String?): String? {
            if (url.isNullOrBlank()) return url
            if (!url.contains("doubanio.com", ignoreCase = true)) return url
            return url
                .replace("/view/photo/s_ratio_poster/", "/view/photo/l_ratio_poster/")
                .replace("/view/photo/m_ratio_poster/", "/view/photo/l_ratio_poster/")
                .replace("/view/photo/sqxs/", "/view/photo/l_ratio_poster/")
                .replace("/view/subject/s/", "/view/subject/l/")
                .replace("/view/subject/m/", "/view/subject/l/")
        }
    }

    suspend fun fetchHot(
        endpoint: String = "https://movie.douban.com/j/search_subjects?type=movie&tag=%E7%83%AD%E9%97%A8&page_limit=20&page_start=0",
        kind: MediaKind = MediaKind.MOVIE
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(endpoint)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .header("Referer", "https://movie.douban.com/")
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return@withContext emptyList()
                val root = json.parseToJsonElement(body).jsonObject
                root["subjects"]?.jsonArray?.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val rate = obj["rate"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                    val cover = upgradePosterUrl(obj["cover"]?.jsonPrimitive?.contentOrNull)
                    MediaItem(
                        id = "douban:$id",
                        title = title,
                        kind = kind,
                        posterUrl = cover,
                        posterReferer = REFERER,
                        externalRatings = ExternalRatings(douban = rate)
                    )
                }.orEmpty()
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Free keyless fallback for "全球热门": fetches Douban hot overseas movies + US/Euro dramas.
     */
    suspend fun fetchHotOverseas(): List<MediaItem> {
        val movies = fetchHot(
            endpoint = "https://movie.douban.com/j/search_subjects?type=movie&tag=%E6%AC%A7%E7%BE%8E&page_limit=20&page_start=0",
            kind = MediaKind.MOVIE
        )
        val dramas = fetchHot(
            endpoint = "https://movie.douban.com/j/search_subjects?type=tv&tag=%E7%BE%8E%E5%89%A7&page_limit=16&page_start=0",
            kind = MediaKind.SERIES
        )
        return (movies + dramas).distinctBy { it.id }
    }

    /**
     * Looks up a crisp HD poster URL from Douban's keyless subject_suggest endpoint
     * and upgrades s_ratio_poster -> l_ratio_poster.
     */
    suspend fun findHdPoster(title: String, year: Int? = null): String? = withContext(Dispatchers.IO) {
        val cleaned = TitleCleaner.clean(title).title.ifBlank { title.trim() }
        if (cleaned.length < 2) return@withContext null
        val encoded = runCatching { URLEncoder.encode(cleaned, "UTF-8") }.getOrNull() ?: return@withContext null
        val req = Request.Builder()
            .url("https://movie.douban.com/j/subject_suggest?q=$encoded")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .header("Referer", REFERER)
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string().orEmpty()
                if (!body.startsWith("[")) return@withContext null
                val arr = json.parseToJsonElement(body).jsonArray
                val targetNorm = normalizeForMatch(cleaned)
                var bestImg: String? = null
                var bestScore = -1
                for (el in arr) {
                    val obj = el as? JsonObject ?: continue
                    val img = obj["img"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") } ?: continue
                    if (img.contains("default_large") || img.contains("movie_default")) continue
                    val candTitle = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val candNorm = normalizeForMatch(candTitle)
                    val candYear = obj["year"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                    val titleScore = when {
                        candNorm == targetNorm -> 100
                        candNorm.startsWith(targetNorm) || targetNorm.startsWith(candNorm) -> 60
                        else -> continue
                    }
                    val yearBonus = when {
                        year != null && candYear != null && candYear == year -> 20
                        year != null && candYear != null && kotlin.math.abs(candYear - year) == 1 -> 10
                        year != null && candYear != null && kotlin.math.abs(candYear - year) > 3 -> -30
                        else -> 0
                    }
                    val total = titleScore + yearBonus
                    if (total > bestScore) {
                        bestScore = total
                        bestImg = img
                    }
                }
                if (bestScore >= 60) upgradePosterUrl(bestImg) else null
            }
        }.getOrNull()
    }

    data class DoubanSuggestion(
        val title: String,
        val year: Int?,
        val kindLabel: String
    )

    /**
     * Keyless real-time movie/TV title autocomplete from Douban's subject_suggest endpoint.
     */
    suspend fun suggestTitles(query: String, limit: Int = 8): List<DoubanSuggestion> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val encoded = runCatching { URLEncoder.encode(clean, "UTF-8") }.getOrNull() ?: return@withContext emptyList()
        val req = Request.Builder()
            .url("https://movie.douban.com/j/subject_suggest?q=$encoded")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .header("Referer", REFERER)
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = resp.body?.string().orEmpty()
                if (!body.startsWith("[")) return@withContext emptyList()
                val arr = json.parseToJsonElement(body).jsonArray
                arr.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (title.isBlank()) return@mapNotNull null
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (type.isNotBlank() && type != "movie" && type != "tv") return@mapNotNull null
                    val year = obj["year"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                    val ep = obj["episode"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val kindLabel = if (type == "tv" || ep.isNotBlank()) "剧集" else "电影"
                    DoubanSuggestion(title = title, year = year, kindLabel = kindLabel)
                }.distinctBy { normalizeForMatch(it.title) }.take(limit)
            }
        }.getOrDefault(emptyList())
    }

    private fun normalizeForMatch(s: String): String =
        s.lowercase().replace(Regex("[\\s·・:：\\-—_《》【】()（）!！?？,，.。]"), "")
}
