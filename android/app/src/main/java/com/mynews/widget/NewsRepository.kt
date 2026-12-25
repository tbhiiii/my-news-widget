package com.mynews.widget

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

object NewsRepository {
    private const val CACHE_PREFS = "my_news_cache"
    private const val KEY_LAST_JSON = "last_news_json"
    private const val KEY_LAST_MANUAL_REFRESH_MS = "last_manual_refresh_ms"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    const val MANUAL_COOLDOWN_MS = 45_000L

    sealed class FetchResult {
        data class Success(val payload: NewsPayload) : FetchResult()
        data class Error(val message: String, val cached: NewsPayload?) : FetchResult()
    }

    fun getRemainingCooldownSeconds(context: Context): Int {
        val lastMs = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_MANUAL_REFRESH_MS, 0L)
        if (lastMs <= 0L) return 0
        val elapsed = System.currentTimeMillis() - lastMs
        if (elapsed < 0L || elapsed >= MANUAL_COOLDOWN_MS) return 0
        return ((MANUAL_COOLDOWN_MS - elapsed + 999L) / 1000L).toInt()
    }

    fun recordManualRefresh(context: Context) {
        context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_MANUAL_REFRESH_MS, System.currentTimeMillis())
            .apply()
    }

    fun loadCached(context: Context): NewsPayload? {
        val raw = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST_JSON, null)
            ?.trim()
        if (raw.isNullOrEmpty()) return null
        return try {
            NewsParser.parse(raw)
        } catch (_: Exception) {
            null
        }
    }

    fun fetchAndCache(context: Context): FetchResult {
        val urlString = Config.getNewsUrl(context)
        val cached = loadCached(context)

        if (Config.isPlaceholderUrl(urlString)) {
            return FetchResult.Error(
                "尚未填写 GitHub Pages 网址，请长按「大马热闻」标题填入您的 news.json 链接。",
                cached
            )
        }
        if (!Config.isValidHttpsUrl(urlString)) {
            return FetchResult.Error(
                "网址格式错误：必须使用 https:// 开头的安全链接。",
                cached
            )
        }

        var conn: HttpURLConnection? = null
        return try {
            val separator = if (urlString.contains("?")) "&" else "?"
            val freshUrl = "$urlString${separator}t=${System.currentTimeMillis() / 60_000}"
            val url = URL(freshUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "MalaysiaNewsWidget/1.0")
            }

            val status = conn.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                return FetchResult.Error("读取失败 (HTTP $status)，请检查仓库是否已开启 GitHub Pages。", cached)
            }

            val body = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use {
                it.readText()
            }
            val parsed = NewsParser.parse(body)
            context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_JSON, body)
                .apply()

            FetchResult.Success(parsed)
        } catch (e: Exception) {
            FetchResult.Error("网络连接失败，目前显示旧资料。", cached)
        } finally {
            conn?.disconnect()
        }
    }
}
