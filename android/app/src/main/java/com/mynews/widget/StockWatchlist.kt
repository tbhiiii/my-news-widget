package com.mynews.widget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class WatchlistEntry(
    val symbol: String,
    val shortName: String
)

object StockWatchlist {
    private const val PREFS_NAME = "my_news_watchlist"
    private const val KEY_ENTRIES = "custom_entries"
    private const val KEY_QUOTES = "custom_quotes_cache"
    private const val CHROME_UA =
        "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    val POPULAR_BURSA_STOCKS: List<WatchlistEntry> = listOf(
        WatchlistEntry("5225.KL", "IHH医保"),
        WatchlistEntry("4197.KL", "森那美 Sime"),
        WatchlistEntry("6888.KL", "亚通 Axiata"),
        WatchlistEntry("3182.KL", "云顶 Genting"),
        WatchlistEntry("4715.KL", "云顶大马"),
        WatchlistEntry("5183.KL", "国油化学"),
        WatchlistEntry("1066.KL", "兴业银行 RHB"),
        WatchlistEntry("5819.KL", "丰隆银行 HLB"),
        WatchlistEntry("4863.KL", "马电讯 TM"),
        WatchlistEntry("5296.KL", "MR DIY"),
        WatchlistEntry("1961.KL", "IOI集团"),
        WatchlistEntry("2445.KL", "吉隆坡甲洞")
    )

    fun normalizeBursaSymbol(rawInput: String): String {
        val cleaned = rawInput.trim().uppercase(Locale.US)
        if (cleaned.isEmpty()) return ""
        if (cleaned.matches(Regex("^\\d{4}$"))) return "$cleaned.KL"
        if (cleaned.matches(Regex("^\\d{4}\\.KL$"))) return cleaned
        if (cleaned.endsWith("=X") || cleaned.startsWith("^") || cleaned.endsWith(".KL")) return cleaned
        return ""
    }

    fun loadEntries(context: Context): List<WatchlistEntry> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ENTRIES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<WatchlistEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val sym = obj.optString("symbol", "").trim()
                val name = obj.optString("short_name", sym).trim()
                if (sym.isNotEmpty()) list.add(WatchlistEntry(sym, name))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveEntries(context: Context, entries: List<WatchlistEntry>) {
        val seen = LinkedHashSet<String>()
        val arr = JSONArray()
        for (entry in entries) {
            if (entry.symbol.isEmpty() || !seen.add(entry.symbol)) continue
            arr.put(
                JSONObject().apply {
                    put("symbol", entry.symbol)
                    put("short_name", entry.shortName.ifEmpty { entry.symbol })
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ENTRIES, arr.toString())
            .apply()
    }

    fun removeEntry(context: Context, symbol: String) {
        val remaining = loadEntries(context).filterNot { it.symbol == symbol }
        saveEntries(context, remaining)
        val cached = loadCachedQuotesMap(context).toMutableMap()
        cached.remove(symbol)
        saveCachedQuotesMap(context, cached)
    }

    fun loadCachedQuotes(context: Context): List<StockItem> {
        val entries = loadEntries(context)
        if (entries.isEmpty()) return emptyList()
        val cachedMap = loadCachedQuotesMap(context)
        return entries.map { entry ->
            cachedMap[entry.symbol] ?: StockItem(
                symbol = entry.symbol,
                name = entry.shortName,
                shortName = entry.shortName,
                unit = "RM",
                priceDisplay = "--",
                change = 0.0,
                changeDisplay = "0.00%",
                changeSign = "flat",
                asOf = "",
                stale = true,
                isCustom = true
            )
        }
    }

    fun refreshCustomStocks(context: Context, onlyMissing: Boolean = false): List<StockItem> {
        val entries = loadEntries(context)
        if (entries.isEmpty()) return emptyList()

        val cachedMap = loadCachedQuotesMap(context).toMutableMap()
        val isTrading = TimeHelper.isBursaTradingWindow()

        for (entry in entries) {
            val hasCache = cachedMap.containsKey(entry.symbol) && cachedMap[entry.symbol]?.priceDisplay != "--"
            val shouldFetch = when {
                !hasCache -> true
                onlyMissing -> false
                !isTrading -> false
                else -> true
            }
            if (!shouldFetch) continue

            val fetched = fetchCustomStockQuote(entry.symbol, entry.shortName)
            if (fetched != null) {
                cachedMap[entry.symbol] = fetched
            }
        }
        saveCachedQuotesMap(context, cachedMap)
        return loadCachedQuotes(context)
    }

    private fun fetchCustomStockQuote(symbol: String, shortName: String): StockItem? {
        var conn: HttpURLConnection? = null
        return try {
            val urlStr = "https://query1.finance.yahoo.com/v8/finance/chart/$symbol?interval=5m&range=1d"
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", CHROME_UA)
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use {
                it.readText()
            }
            val root = JSONObject(body)
            val resultArr = root.optJSONObject("chart")?.optJSONArray("result") ?: return null
            if (resultArr.length() == 0) return null
            val meta = resultArr.getJSONObject(0).optJSONObject("meta") ?: return null

            val price = meta.optDouble("regularMarketPrice", Double.NaN)
            val prev = meta.optDouble("chartPreviousClose", meta.optDouble("previousClose", Double.NaN))
            if (price.isNaN() || price <= 0.0) return null

            val change = if (!prev.isNaN() && prev > 0.0) price - prev else 0.0
            val changePctRaw = if (!prev.isNaN() && prev > 0.0) (change / prev) * 100.0 else 0.0
            val changePct = Math.round(changePctRaw * 100.0) / 100.0
            val sign = when {
                changePct > 0.0 -> "up"
                changePct < 0.0 -> "down"
                else -> "flat"
            }
            val prefix = if (sign == "up") "+" else ""

            val marketTimeSec = meta.optLong("regularMarketTime", 0L)
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT+8")
            }
            val asOfStr = if (marketTimeSec > 0L) fmt.format(Date(marketTimeSec * 1000L)) else ""

            val displayName = shortName.ifEmpty {
                meta.optString("shortName", symbol).take(12)
            }

            StockItem(
                symbol = symbol,
                name = meta.optString("longName", meta.optString("shortName", displayName)),
                shortName = displayName,
                unit = if (symbol.endsWith("=X")) "FX" else "RM",
                priceDisplay = String.format(Locale.US, "%,.2f", price),
                change = change,
                changeDisplay = "$prefix${String.format(Locale.US, "%.2f", changePct)}%",
                changeSign = sign,
                asOf = asOfStr,
                stale = false,
                isCustom = true
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun loadCachedQuotesMap(context: Context): Map<String, StockItem> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_QUOTES, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, StockItem>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val sym = keys.next()
                val s = obj.optJSONObject(sym) ?: continue
                map[sym] = StockItem(
                    symbol = sym,
                    name = s.optString("name", sym),
                    shortName = s.optString("short_name", sym),
                    unit = s.optString("unit", "RM"),
                    priceDisplay = s.optString("price_display", "--"),
                    change = s.optDouble("change", 0.0),
                    changeDisplay = s.optString("change_display", "0.00%"),
                    changeSign = s.optString("change_sign", "flat"),
                    asOf = s.optString("as_of", ""),
                    stale = s.optBoolean("stale", false),
                    isCustom = true
                )
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun saveCachedQuotesMap(context: Context, map: Map<String, StockItem>) {
        val root = JSONObject()
        for ((sym, s) in map) {
            root.put(
                sym,
                JSONObject().apply {
                    put("name", s.name)
                    put("short_name", s.shortName)
                    put("unit", s.unit)
                    put("price_display", s.priceDisplay)
                    put("change", s.change)
                    put("change_display", s.changeDisplay)
                    put("change_sign", s.changeSign)
                    put("as_of", s.asOf)
                    put("stale", s.stale)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUOTES, root.toString())
            .apply()
    }
}
