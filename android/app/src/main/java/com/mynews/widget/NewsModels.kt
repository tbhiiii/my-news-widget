package com.mynews.widget

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class StockItem(
    val symbol: String,
    val name: String,
    val shortName: String,
    val unit: String,
    val priceDisplay: String,
    val change: Double,
    val changeDisplay: String,
    val changeSign: String,
    val asOf: String,
    val stale: Boolean,
    val isCustom: Boolean = false
) {
    fun formatChangeWithDiff(): String {
        val diffAbs = kotlin.math.abs(change)
        val decimals = if (unit == "FX") 3 else 2
        val diffText = when (changeSign) {
            "up" -> "+${String.format(Locale.US, "%.${decimals}f", diffAbs)}"
            "down" -> "-${String.format(Locale.US, "%.${decimals}f", diffAbs)}"
            else -> String.format(Locale.US, "%.${decimals}f", 0.0)
        }
        return "$diffText ($changeDisplay)"
    }
}

data class NewsItem(
    val id: String,
    val title: String,
    val summary: String,
    val url: String,
    val source: String,
    val category: String,
    val publishedAt: String,
    val clusterCount: Int = 1,
    val imageUrl: String = ""
)

data class TopicGroup(
    val topicId: String,
    val topicTitle: String,
    val category: String,
    val hotScore: Double,
    val hotLevel: String,
    val sourceCount: Int,
    val articleCount: Int,
    val latestAt: String,
    val articles: List<NewsItem>
)

enum class DataFreshness {
    FRESH,
    DELAYED,
    STALE,
    UNKNOWN
}

data class FreshnessInfo(
    val freshness: DataFreshness,
    val widgetLabel: String,
    val appLabel: String
)

data class NewsPayload(
    val updatedAt: String,
    val updatedTimeShort: String,
    val marketOpen: Boolean,
    val marketStatus: String,
    val stocks: List<StockItem>,
    val topHeadlines: List<NewsItem>,
    val categories: Map<String, List<NewsItem>>,
    val topics: List<TopicGroup> = emptyList()
) {
    fun allUniqueNews(): List<NewsItem> {
        val seenIds = LinkedHashSet<String>()
        val result = ArrayList<NewsItem>()
        for (item in topHeadlines) {
            if (seenIds.add(item.id)) {
                result.add(item)
            }
        }
        val order = listOf("政治", "财经", "股票", "社会", "综合")
        for (cat in order) {
            val list = categories[cat].orEmpty()
            for (item in list) {
                if (seenIds.add(item.id)) {
                    result.add(item)
                }
            }
        }
        return result
    }
}

object TimeHelper {
    private val myTz: TimeZone = TimeZone.getTimeZone("GMT+8")

    fun isBursaTradingWindow(nowMs: Long = System.currentTimeMillis()): Boolean {
        val cal = Calendar.getInstance(myTz).apply { timeInMillis = nowMs }
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) return false
        val hhmm = cal.get(Calendar.HOUR_OF_DAY) * 100 + cal.get(Calendar.MINUTE)
        return (hhmm in 855..1235) || (hhmm in 1425..1710)
    }

    fun compactDateTime(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.length >= 16 && trimmed[4] == '-' && trimmed[7] == '-') {
            trimmed.substring(5, 16)
        } else {
            trimmed
        }
    }

    fun evaluateFreshness(updatedAt: String, nowMs: Long = System.currentTimeMillis()): FreshnessInfo {
        val trimmed = updatedAt.trim()
        if (trimmed.isEmpty()) {
            return FreshnessInfo(DataFreshness.UNKNOWN, "--:--", "未知时间")
        }
        return try {
            val parser = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
                timeZone = myTz
                isLenient = false
            }
            val parsedDate = parser.parse(trimmed)
                ?: return FreshnessInfo(DataFreshness.UNKNOWN, compactDateTime(trimmed), compactDateTime(trimmed))

            val ageMs = nowMs - parsedDate.time
            val ageMinutes = ageMs / 60_000L

            val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = myTz }
            val hhmmFmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = myTz }
            val mmddHhmmFmt = SimpleDateFormat("MM/dd HH:mm", Locale.US).apply { timeZone = myTz }

            val isToday = dayFmt.format(parsedDate) == dayFmt.format(nowMs)
            val hhmm = hhmmFmt.format(parsedDate)
            val mmddHhmm = mmddHhmmFmt.format(parsedDate)

            when {
                ageMinutes > 24 * 60 -> FreshnessInfo(
                    freshness = DataFreshness.STALE,
                    widgetLabel = "已逾1天未更新",
                    appLabel = "$mmddHhmm (已逾1天)"
                )
                ageMinutes >= 120 -> FreshnessInfo(
                    freshness = DataFreshness.DELAYED,
                    widgetLabel = if (isToday) "今日 $hhmm (较久)" else "$mmddHhmm (较久)",
                    appLabel = if (isToday) "今日 $hhmm (较久)" else "$mmddHhmm (较久)"
                )
                else -> FreshnessInfo(
                    freshness = DataFreshness.FRESH,
                    widgetLabel = if (isToday) "今日 $hhmm" else mmddHhmm,
                    appLabel = if (isToday) "今日 $hhmm" else mmddHhmm
                )
            }
        } catch (_: Exception) {
            FreshnessInfo(DataFreshness.UNKNOWN, compactDateTime(trimmed), compactDateTime(trimmed))
        }
    }
}

object NewsParser {
    fun parse(rawJson: String): NewsPayload {
        val root = JSONObject(rawJson)
        val updatedAt = root.optString("updated_at", "")
        val updatedTime = root.optString("updated_time", "").ifEmpty {
            if (updatedAt.length >= 5) updatedAt.takeLast(5) else "--:--"
        }

        val stocks = parseStocks(root.optJSONArray("stocks"))
        val topHeadlines = parseNewsArray(root.optJSONArray("top_headlines"))

        val categories = LinkedHashMap<String, List<NewsItem>>()
        val catObj = root.optJSONObject("categories")
        if (catObj != null) {
            val keys = catObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                categories[key] = parseNewsArray(catObj.optJSONArray(key))
            }
        }

        val topics = parseTopics(root.optJSONArray("topics"))

        return NewsPayload(
            updatedAt = updatedAt,
            updatedTimeShort = updatedTime,
            marketOpen = root.optBoolean("market_open", false),
            marketStatus = root.optString("market_status", ""),
            stocks = stocks,
            topHeadlines = topHeadlines,
            categories = categories,
            topics = topics
        )
    }

    private fun parseStocks(arr: JSONArray?): List<StockItem> {
        if (arr == null) return emptyList()
        val list = ArrayList<StockItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                StockItem(
                    symbol = obj.optString("symbol", ""),
                    name = obj.optString("name", ""),
                    shortName = obj.optString("short_name", obj.optString("name", "")),
                    unit = obj.optString("unit", ""),
                    priceDisplay = obj.optString("price_display", "--"),
                    change = obj.optDouble("change", 0.0),
                    changeDisplay = obj.optString("change_display", "0.00%"),
                    changeSign = obj.optString("change_sign", "flat"),
                    asOf = obj.optString("as_of", ""),
                    stale = obj.optBoolean("stale", false)
                )
            )
        }
        return list
    }

    private fun parseNewsArray(arr: JSONArray?): List<NewsItem> {
        if (arr == null) return emptyList()
        val list = ArrayList<NewsItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("title", "").trim()
            val url = obj.optString("url", "").trim()
            if (title.isEmpty() || url.isEmpty()) continue
            list.add(
                NewsItem(
                    id = obj.optString("id", url.hashCode().toString()),
                    title = title,
                    summary = obj.optString("summary", "点击下方「查看原文」阅读完整报道。"),
                    url = url,
                    source = obj.optString("source", ""),
                    category = obj.optString("category", "综合"),
                    publishedAt = obj.optString("published_at", ""),
                    clusterCount = obj.optInt("cluster_count", 1).coerceAtLeast(1),
                    imageUrl = obj.optString("image_url", "").trim()
                )
            )
        }
        return list
    }

    private fun parseTopics(arr: JSONArray?): List<TopicGroup> {
        if (arr == null) return emptyList()
        val list = ArrayList<TopicGroup>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("topic_title", "").trim()
            if (title.isEmpty()) continue
            list.add(
                TopicGroup(
                    topicId = obj.optString("topic_id", title.hashCode().toString()),
                    topicTitle = title,
                    category = obj.optString("category", "综合"),
                    hotScore = obj.optDouble("hot_score", 0.0),
                    hotLevel = obj.optString("hot_level", "持续关注"),
                    sourceCount = obj.optInt("source_count", 1).coerceAtLeast(1),
                    articleCount = obj.optInt("article_count", 1).coerceAtLeast(1),
                    latestAt = obj.optString("latest_at", ""),
                    articles = parseNewsArray(obj.optJSONArray("articles"))
                )
            )
        }
        return list
    }
}
