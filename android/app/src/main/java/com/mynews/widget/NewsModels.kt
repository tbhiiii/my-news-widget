package com.mynews.widget

import org.json.JSONArray
import org.json.JSONObject

data class StockItem(
    val symbol: String,
    val name: String,
    val shortName: String,
    val unit: String,
    val priceDisplay: String,
    val changeDisplay: String,
    val changeSign: String,
    val stale: Boolean
)

data class NewsItem(
    val id: String,
    val title: String,
    val summary: String,
    val url: String,
    val source: String,
    val category: String,
    val publishedAt: String
)

data class NewsPayload(
    val updatedAt: String,
    val updatedTimeShort: String,
    val stocks: List<StockItem>,
    val topHeadlines: List<NewsItem>,
    val categories: Map<String, List<NewsItem>>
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

        return NewsPayload(
            updatedAt = updatedAt,
            updatedTimeShort = updatedTime,
            stocks = stocks,
            topHeadlines = topHeadlines,
            categories = categories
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
                    changeDisplay = obj.optString("change_display", "0.00%"),
                    changeSign = obj.optString("change_sign", "flat"),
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
                    publishedAt = obj.optString("published_at", "")
                )
            )
        }
        return list
    }
}
