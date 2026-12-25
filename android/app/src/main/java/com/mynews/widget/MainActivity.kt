package com.mynews.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var tvUpdatedAt: TextView
    private lateinit var tvStatusBanner: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var btnFontSize: TextView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var recyclerNews: RecyclerView

    private lateinit var tabViews: Map<String, TextView>
    private lateinit var newsAdapter: NewsAdapter

    private var currentPayload: NewsPayload? = null
    private var customStocks: List<StockItem> = emptyList()
    private var selectedCategory: String = TAB_ALL
    private var pendingExpandNewsId: String? = null
    private var lastFetchElapsedMs: Long = 0L
    private var isExtraLargeFont: Boolean = false
    private val readIds = LinkedHashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val rootView = findViewById<View>(R.id.main_root)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        NewsSyncJobService.schedulePeriodicSync(applicationContext)

        val uiPrefs = getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
        isExtraLargeFont = uiPrefs.getBoolean(KEY_EXTRA_LARGE_FONT, false)
        readIds.addAll(uiPrefs.getStringSet(KEY_READ_IDS, emptySet()).orEmpty())

        tvUpdatedAt = findViewById(R.id.tv_updated_at)
        tvStatusBanner = findViewById(R.id.tv_status_banner)
        tvEmpty = findViewById(R.id.tv_empty)
        btnFontSize = findViewById(R.id.btn_font_size)
        swipeRefresh = findViewById(R.id.swipe_refresh)
        recyclerNews = findViewById(R.id.recycler_news)

        tabViews = linkedMapOf(
            TAB_ALL to findViewById(R.id.tab_all),
            TAB_HOT to findViewById(R.id.tab_hot),
            "政治" to findViewById(R.id.tab_politics),
            "财经" to findViewById(R.id.tab_finance),
            "股票" to findViewById(R.id.tab_stocks),
            "社会" to findViewById(R.id.tab_society)
        )

        newsAdapter = NewsAdapter(
            scope = lifecycleScope,
            onOpenUrl = { url -> openExternalBrowser(url) },
            onShare = { item -> shareNewsItem(item) },
            onMarkRead = { id -> markAsRead(id) },
            onStockClick = { stock -> showStockDetailDialog(stock) },
            onManageStocks = { showManageWatchlistDialog() }
        )
        newsAdapter.setExtraLargeFont(isExtraLargeFont)
        newsAdapter.setReadIds(readIds)

        recyclerNews.layoutManager = LinearLayoutManager(this)
        recyclerNews.adapter = newsAdapter

        for ((category, view) in tabViews) {
            view.setOnClickListener { selectCategory(category) }
        }

        updateFontButtonLabel()
        btnFontSize.setOnClickListener { toggleFontSize() }
        findViewById<TextView>(R.id.btn_refresh).setOnClickListener { manualRefresh() }
        findViewById<TextView>(R.id.tv_app_title).setOnLongClickListener {
            showUrlSettingsDialog()
            true
        }
        swipeRefresh.setOnRefreshListener { manualRefresh() }

        pendingExpandNewsId = intent?.getStringExtra(NewsWidgetProvider.EXTRA_NEWS_ID)
        customStocks = StockWatchlist.loadCachedQuotes(this)

        NewsRepository.loadCached(this)?.let { cached ->
            currentPayload = cached
            renderPayload(cached)
        }

        updateTabStyles()
        refreshFromRemote(isManual = false)
    }

    override fun onStart() {
        super.onStart()
        val now = SystemClock.elapsedRealtime()
        if (lastFetchElapsedMs > 0L && now - lastFetchElapsedMs > 60_000L) {
            refreshFromRemote(isManual = false)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val targetId = intent.getStringExtra(NewsWidgetProvider.EXTRA_NEWS_ID)
        if (!targetId.isNullOrEmpty()) {
            pendingExpandNewsId = targetId
            selectCategory(TAB_ALL)
        }
    }

    private fun toggleFontSize() {
        isExtraLargeFont = !isExtraLargeFont
        getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_EXTRA_LARGE_FONT, isExtraLargeFont)
            .apply()
        updateFontButtonLabel()
        newsAdapter.setExtraLargeFont(isExtraLargeFont)
    }

    private fun updateFontButtonLabel() {
        btnFontSize.text = getString(
            if (isExtraLargeFont) R.string.action_font_std else R.string.action_font_large
        )
    }

    private fun markAsRead(newsId: String) {
        if (readIds.add(newsId)) {
            if (readIds.size > 150) {
                val it = readIds.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
                .edit()
                .putStringSet(KEY_READ_IDS, LinkedHashSet(readIds))
                .apply()
            newsAdapter.setReadIds(readIds)
        }
    }

    private fun selectCategory(category: String) {
        selectedCategory = category
        updateTabStyles()
        renderContent()
    }

    private fun updateTabStyles() {
        for ((cat, view) in tabViews) {
            val active = cat == selectedCategory
            view.setBackgroundResource(if (active) R.drawable.tab_selected_bg else R.drawable.tab_unselected_bg)
            view.setTextColor(
                ContextCompat.getColor(this, if (active) R.color.bg_white else R.color.text_primary)
            )
        }
    }

    private fun manualRefresh() {
        val remaining = NewsRepository.getRemainingCooldownSeconds(this)
        if (remaining > 0) {
            swipeRefresh.isRefreshing = false
            Toast.makeText(this, "刚刚已刷新，请等 ${remaining} 秒后再试", Toast.LENGTH_SHORT).show()
            return
        }
        NewsRepository.recordManualRefresh(this)
        refreshFromRemote(isManual = true)
    }

    private fun refreshFromRemote(isManual: Boolean) {
        val previousUpdatedAt = currentPayload?.updatedAt
        swipeRefresh.isRefreshing = true
        lifecycleScope.launch {
            val (result, updatedCustom) = withContext(Dispatchers.IO) {
                val r = NewsRepository.fetchAndCache(applicationContext)
                val c = StockWatchlist.refreshCustomStocks(applicationContext, onlyMissing = false)
                r to c
            }
            customStocks = updatedCustom
            swipeRefresh.isRefreshing = false
            when (result) {
                is NewsRepository.FetchResult.Success -> {
                    lastFetchElapsedMs = SystemClock.elapsedRealtime()
                    currentPayload = result.payload
                    renderPayload(result.payload)
                    NewsWidgetProvider.triggerLocalRedraw(applicationContext)
                    if (isManual) {
                        val info = TimeHelper.evaluateFreshness(result.payload.updatedAt)
                        val msg = if (previousUpdatedAt == result.payload.updatedAt) {
                            "目前已是云端最新（更新于 ${info.appLabel}，每15分钟自动更新）"
                        } else {
                            "已更新至最新内容"
                        }
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
                is NewsRepository.FetchResult.Error -> {
                    result.cached?.let {
                        currentPayload = it
                        renderPayload(it)
                    }
                    tvStatusBanner.visibility = View.VISIBLE
                    tvStatusBanner.text = if (result.cached != null) {
                        getString(R.string.label_network_using_cache)
                    } else {
                        result.message
                    }
                    if (currentPayload == null) {
                        tvUpdatedAt.text = "尚未连接数据源"
                        tvEmpty.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun renderPayload(payload: NewsPayload) {
        val info = TimeHelper.evaluateFreshness(payload.updatedAt)
        tvUpdatedAt.text = getString(R.string.label_updated_prefix) + info.appLabel
        val colorRes = when (info.freshness) {
            DataFreshness.STALE -> R.color.stock_down
            DataFreshness.DELAYED -> R.color.status_stale_warn
            else -> R.color.text_secondary
        }
        tvUpdatedAt.setTextColor(ContextCompat.getColor(this, colorRes))

        if (info.freshness == DataFreshness.STALE) {
            tvStatusBanner.visibility = View.VISIBLE
            tvStatusBanner.text = getString(R.string.label_stale_over_day)
        } else {
            tvStatusBanner.visibility = View.GONE
        }

        renderContent()
    }

    private fun combinedStocks(payload: NewsPayload): List<StockItem> {
        val existingSymbols = payload.stocks.map { it.symbol }.toSet()
        val extras = customStocks.filterNot { it.symbol in existingSymbols }
        return payload.stocks + extras
    }

    private fun renderContent() {
        val payload = currentPayload
        if (payload == null) {
            newsAdapter.submitData(emptyList(), "", false, emptyList(), emptyList(), "", null)
            tvEmpty.text = getString(R.string.label_empty_news)
            tvEmpty.visibility = View.VISIBLE
            return
        }

        val showStocks = selectedCategory == TAB_ALL || selectedCategory == "股票"
        val displayStocks = if (showStocks) combinedStocks(payload) else emptyList()

        if (selectedCategory == TAB_HOT) {
            val topics = payload.topics
            if (topics.isEmpty()) {
                tvEmpty.text = getString(R.string.label_empty_topics)
                tvEmpty.visibility = View.VISIBLE
            } else {
                tvEmpty.visibility = View.GONE
            }
            newsAdapter.submitData(
                newStocks = emptyList(),
                newMarketStatus = payload.marketStatus,
                newMarketOpen = payload.marketOpen,
                newItems = emptyList(),
                newTopics = topics,
                newEmptyMessage = "",
                expandTargetId = null
            )
            return
        }

        val items = when (selectedCategory) {
            TAB_ALL -> payload.allUniqueNews()
            else -> payload.categories[selectedCategory].orEmpty()
        }

        val emptyText = if (items.isEmpty()) {
            if (selectedCategory == "股票") {
                getString(R.string.label_empty_stocks_news)
            } else {
                getString(R.string.label_empty_news)
            }
        } else {
            ""
        }

        if (items.isEmpty() && displayStocks.isEmpty()) {
            tvEmpty.text = emptyText
            tvEmpty.visibility = View.VISIBLE
        } else {
            tvEmpty.visibility = View.GONE
        }

        val expandId = pendingExpandNewsId
        if (!expandId.isNullOrEmpty()) {
            markAsRead(expandId)
        }
        newsAdapter.submitData(
            newStocks = displayStocks,
            newMarketStatus = payload.marketStatus,
            newMarketOpen = payload.marketOpen,
            newItems = items,
            newTopics = emptyList(),
            newEmptyMessage = emptyText,
            expandTargetId = expandId
        )
        if (!expandId.isNullOrEmpty()) {
            val pos = items.indexOfFirst { it.id == expandId }
            if (pos >= 0) {
                val adapterPos = if (displayStocks.isNotEmpty()) pos + 1 else pos
                recyclerNews.scrollToPosition(adapterPos)
                pendingExpandNewsId = null
            }
        }
    }

    private fun showStockDetailDialog(stock: StockItem) {
        val statusText = when {
            stock.unit == "FX" -> "外汇参考价"
            currentPayload?.marketStatus == "休市中" -> "马股休市中（最新收盘）"
            currentPayload?.marketOpen == true -> "马股交易中"
            else -> "参考行情"
        }
        val priceLine = if (stock.unit == "FX") "RM ${stock.priceDisplay}" else stock.priceDisplay
        val msg = buildString {
            append("名称：${stock.name} (${stock.symbol})\n")
            append("最新：$priceLine\n")
            append("涨跌：${stock.formatChangeWithDiff()}\n")
            if (stock.asOf.isNotEmpty()) {
                append("时间：${stock.asOf} (UTC+8)\n")
            }
            append("状态：$statusText")
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(stock.shortName)
            .setMessage(msg)
            .setPositiveButton("查看详细走势") { _, _ ->
                val url = "https://finance.yahoo.com/quote/${Uri.encode(stock.symbol)}"
                openExternalBrowser(url)
            }
            .setNegativeButton("关闭", null)

        if (stock.isCustom) {
            builder.setNeutralButton("移除自选") { _, _ ->
                StockWatchlist.removeEntry(this, stock.symbol)
                customStocks = StockWatchlist.loadCachedQuotes(this)
                renderContent()
                Toast.makeText(this, "已移除 ${stock.shortName}", Toast.LENGTH_SHORT).show()
            }
        }

        val dialog = builder.show()
        dialog.findViewById<TextView>(android.R.id.message)?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
    }

    private fun showManageWatchlistDialog() {
        val currentEntries = StockWatchlist.loadEntries(this)
        val currentSymbols = currentEntries.map { it.symbol }.toMutableSet()
        val popularSymbols = StockWatchlist.POPULAR_BURSA_STOCKS.map { it.symbol }.toSet()
        val customManualEntries = currentEntries.filterNot { it.symbol in popularSymbols }

        val pad = (18 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        val hint = TextView(this).apply {
            text = "勾选常用马股，或输入4位股票代号（如 5225）："
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
        }
        container.addView(hint)

        val codeInput = EditText(this).apply {
            this.hint = "输入代号，例如 5225"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        }
        container.addView(codeInput)

        val checkBoxes = ArrayList<Pair<WatchlistEntry, CheckBox>>()
        for (entry in StockWatchlist.POPULAR_BURSA_STOCKS) {
            val cb = CheckBox(this).apply {
                text = "${entry.shortName} (${entry.symbol.removeSuffix(".KL")})"
                textSize = 17f
                isChecked = entry.symbol in currentSymbols
            }
            checkBoxes.add(entry to cb)
            container.addView(cb)
        }

        for (manual in customManualEntries) {
            val cb = CheckBox(this).apply {
                text = "${manual.shortName} (${manual.symbol.removeSuffix(".KL")})"
                textSize = 17f
                isChecked = true
            }
            checkBoxes.add(manual to cb)
            container.addView(cb)
        }

        val scroll = ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("管理自选股票")
            .setView(scroll)
            .setPositiveButton("保存并更新") { _, _ ->
                val selected = checkBoxes.filter { it.second.isChecked }.map { it.first }.toMutableList()
                val rawCode = codeInput.text.toString().trim()
                if (rawCode.isNotEmpty()) {
                    val norm = StockWatchlist.normalizeBursaSymbol(rawCode)
                    if (norm.isNotEmpty()) {
                        selected.add(WatchlistEntry(norm, norm.removeSuffix(".KL")))
                    } else {
                        Toast.makeText(this, "代号格式无效，请输入4位数字（如 5225）", Toast.LENGTH_LONG).show()
                    }
                }
                StockWatchlist.saveEntries(this, selected)
                customStocks = StockWatchlist.loadCachedQuotes(this)
                renderContent()
                lifecycleScope.launch {
                    val refreshed = withContext(Dispatchers.IO) {
                        StockWatchlist.refreshCustomStocks(applicationContext, onlyMissing = true)
                    }
                    customStocks = refreshed
                    renderContent()
                    Toast.makeText(this@MainActivity, "自选股已更新", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openExternalBrowser(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            Toast.makeText(this, "无效的链接", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "未找到可用的浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareNewsItem(item: NewsItem) {
        val shareText = "【大马热闻】${item.title}\n\n${item.summary}\n\n原文：${item.url}"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        try {
            startActivity(Intent.createChooser(sendIntent, "分享新闻给家人"))
        } catch (_: Exception) {
            Toast.makeText(this, "无法打开分享", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showUrlSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }

        val hint = TextView(this).apply {
            text = "请输入您 GitHub Pages 的 news.json 安全网址（必须以 https:// 开头）："
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
        }

        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(Config.getNewsUrl(this@MainActivity))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setSelection(text.length)
        }

        container.addView(hint)
        container.addView(input)

        AlertDialog.Builder(this)
            .setTitle("数据源网址设置")
            .setView(container)
            .setPositiveButton("保存并刷新") { _, _ ->
                val entered = input.text.toString().trim()
                if (Config.setNewsUrl(this, entered)) {
                    refreshFromRemote(isManual = true)
                } else {
                    Toast.makeText(this, "请输入正确的 https:// 网址", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("恢复默认") { _, _ ->
                Config.resetNewsUrl(this)
                refreshFromRemote(isManual = true)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private class NewsAdapter(
        private val scope: CoroutineScope,
        private val onOpenUrl: (String) -> Unit,
        private val onShare: (NewsItem) -> Unit,
        private val onMarkRead: (String) -> Unit,
        private val onStockClick: (StockItem) -> Unit,
        private val onManageStocks: () -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var stocks: List<StockItem> = emptyList()
        private var marketStatus: String = ""
        private var marketOpen: Boolean = false
        private var items: List<NewsItem> = emptyList()
        private var topics: List<TopicGroup> = emptyList()
        private var emptyMessage: String = ""
        private var expandedId: String? = null
        private var expandedTopicId: String? = null
        private var extraLargeFont: Boolean = false
        private var readIds: Set<String> = emptySet()

        fun setExtraLargeFont(enabled: Boolean) {
            extraLargeFont = enabled
            notifyDataSetChanged()
        }

        fun setReadIds(ids: Set<String>) {
            readIds = ids.toSet()
            notifyDataSetChanged()
        }

        fun submitData(
            newStocks: List<StockItem>,
            newMarketStatus: String,
            newMarketOpen: Boolean,
            newItems: List<NewsItem>,
            newTopics: List<TopicGroup>,
            newEmptyMessage: String,
            expandTargetId: String?
        ) {
            stocks = newStocks
            marketStatus = newMarketStatus
            marketOpen = newMarketOpen
            items = newItems
            topics = newTopics
            emptyMessage = newEmptyMessage
            if (!expandTargetId.isNullOrEmpty()) {
                expandedId = expandTargetId
            }
            notifyDataSetChanged()
        }

        private fun hasStocksHeader(): Boolean = stocks.isNotEmpty()
        private fun isTopicMode(): Boolean = topics.isNotEmpty()
        private fun hasEmptyRow(): Boolean = hasStocksHeader() && items.isEmpty() && emptyMessage.isNotEmpty()

        override fun getItemViewType(position: Int): Int {
            if (isTopicMode()) return VIEW_TYPE_TOPIC
            if (hasStocksHeader() && position == 0) return VIEW_TYPE_STOCKS_HEADER
            if (hasEmptyRow() && position == 1) return VIEW_TYPE_EMPTY
            return VIEW_TYPE_NEWS
        }

        override fun getItemCount(): Int {
            if (isTopicMode()) return topics.size
            val headerCount = if (hasStocksHeader()) 1 else 0
            val bodyCount = if (items.isNotEmpty()) items.size else if (hasEmptyRow()) 1 else 0
            return headerCount + bodyCount
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                VIEW_TYPE_STOCKS_HEADER -> StocksHeaderHolder(inflater.inflate(R.layout.item_stocks_header, parent, false))
                VIEW_TYPE_EMPTY -> EmptyHolder(inflater.inflate(R.layout.item_empty_state, parent, false))
                VIEW_TYPE_TOPIC -> TopicViewHolder(inflater.inflate(R.layout.item_topic, parent, false))
                else -> NewsViewHolder(inflater.inflate(R.layout.item_news, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder) {
                is StocksHeaderHolder -> holder.bind(stocks, marketStatus, marketOpen, onStockClick, onManageStocks)
                is EmptyHolder -> holder.bind(emptyMessage)
                is TopicViewHolder -> bindTopic(holder, position)
                is NewsViewHolder -> bindNews(holder, position)
            }
        }

        private fun bindTopic(holder: TopicViewHolder, position: Int) {
            val topic = topics[position]
            val ctx = holder.itemView.context
            val isExpanded = topic.topicId == expandedTopicId

            val fire = if (topic.hotLevel == "全马焦点") "🔥🔥 " else if (topic.hotLevel == "热门关注") "🔥 " else "• "
            holder.tvBadge.text = "NO.${position + 1} $fire${topic.hotLevel} · ${topic.sourceCount}家报社 · ${topic.articleCount}篇"
            val badgeColor = when (topic.hotLevel) {
                "全马焦点" -> R.color.stock_down
                "热门关注" -> R.color.status_stale_warn
                else -> R.color.text_secondary
            }
            holder.tvBadge.setTextColor(ContextCompat.getColor(ctx, badgeColor))

            holder.tvTitle.text = topic.topicTitle
            holder.tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (extraLargeFont) 25f else 21f)
            val compactTime = TimeHelper.compactDateTime(topic.latestAt)
            val toggleHint = if (isExpanded) "点击收起报道" else "点击查看各报社报道 ›"
            holder.tvMeta.text = "[${topic.category}] 最新 $compactTime · $toggleHint"

            holder.layoutArticles.visibility = if (isExpanded) View.VISIBLE else View.GONE
            holder.layoutArticles.removeAllViews()

            if (isExpanded) {
                val inflater = LayoutInflater.from(ctx)
                val density = ctx.resources.displayMetrics.density
                for (art in topic.articles) {
                    val divider = View(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (1 * density).toInt().coerceAtLeast(1)
                        ).apply {
                            topMargin = (8 * density).toInt()
                            bottomMargin = (8 * density).toInt()
                        }
                        setBackgroundColor(ContextCompat.getColor(ctx, R.color.divider_light))
                    }
                    holder.layoutArticles.addView(divider)

                    val row = inflater.inflate(R.layout.item_news, holder.layoutArticles, false)
                    val tvMeta = row.findViewById<TextView>(R.id.tv_news_meta)
                    val tvTitle = row.findViewById<TextView>(R.id.tv_news_title)
                    val ivThumb = row.findViewById<ImageView>(R.id.iv_news_thumb)
                    val detail = row.findViewById<View>(R.id.layout_news_detail)
                    val tvSummary = row.findViewById<TextView>(R.id.tv_news_summary)
                    val btnOpen = row.findViewById<TextView>(R.id.btn_open_url)
                    val btnShare = row.findViewById<TextView>(R.id.btn_share)

                    tvMeta.text = "${art.source} · ${TimeHelper.compactDateTime(art.publishedAt)}"
                    tvTitle.text = art.title
                    tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (extraLargeFont) 21f else 18f)
                    tvSummary.text = art.summary
                    tvSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (extraLargeFont) 19f else 16f)
                    detail.visibility = View.VISIBLE

                    if (art.imageUrl.startsWith("https://")) {
                        ImageLoader.load(scope, ivThumb, art.imageUrl, art.url)
                    } else {
                        ivThumb.visibility = View.GONE
                    }
                    btnOpen.setOnClickListener { onOpenUrl(art.url) }
                    btnShare.setOnClickListener { onShare(art) }
                    holder.layoutArticles.addView(row)
                }
            }

            holder.itemView.setOnClickListener {
                expandedTopicId = if (isExpanded) null else topic.topicId
                notifyDataSetChanged()
            }
        }

        private fun bindNews(newsHolder: NewsViewHolder, position: Int) {
            val newsPos = if (hasStocksHeader()) position - 1 else position
            val item = items[newsPos]
            val ctx = newsHolder.itemView.context
            val isExpanded = item.id == expandedId
            val isRead = readIds.contains(item.id)

            val compactTime = TimeHelper.compactDateTime(item.publishedAt)
            val timePart = if (compactTime.isNotEmpty()) " · $compactTime" else ""
            val hotPart = if (item.clusterCount >= 2) " · ${item.clusterCount}家" else ""
            val readPart = if (isRead) " · 已读" else ""
            newsHolder.tvMeta.text = "[${item.category}] ${item.source}$timePart$hotPart$readPart"

            newsHolder.tvTitle.text = item.title
            newsHolder.tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (extraLargeFont) 26f else 22f)
            newsHolder.tvTitle.setTextColor(
                ContextCompat.getColor(ctx, if (isRead) R.color.text_secondary else R.color.text_primary)
            )

            newsHolder.tvSummary.text = item.summary
            newsHolder.tvSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (extraLargeFont) 21f else 18f)
            newsHolder.layoutDetail.visibility = if (isExpanded) View.VISIBLE else View.GONE

            val hasImg = item.imageUrl.startsWith("https://")
            if (hasImg && !isExpanded) {
                ImageLoader.load(scope, newsHolder.ivThumb, item.imageUrl, item.url)
            } else {
                newsHolder.ivThumb.visibility = View.GONE
            }

            if (hasImg && isExpanded) {
                ImageLoader.load(scope, newsHolder.ivImage, item.imageUrl, item.url)
            } else {
                newsHolder.ivImage.visibility = View.GONE
            }

            newsHolder.itemView.setOnClickListener {
                if (!isExpanded) {
                    onMarkRead(item.id)
                    expandedId = item.id
                } else {
                    expandedId = null
                }
                notifyDataSetChanged()
            }
            newsHolder.btnOpenUrl.setOnClickListener { onOpenUrl(item.url) }
            newsHolder.btnShare.setOnClickListener { onShare(item) }
        }

        class EmptyHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val tvEmptyItem: TextView = view.findViewById(R.id.tv_empty_item)
            fun bind(message: String) {
                tvEmptyItem.text = message
            }
        }

        class TopicViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvBadge: TextView = view.findViewById(R.id.tv_topic_badge)
            val tvTitle: TextView = view.findViewById(R.id.tv_topic_title)
            val tvMeta: TextView = view.findViewById(R.id.tv_topic_meta)
            val layoutArticles: LinearLayout = view.findViewById(R.id.layout_topic_articles)
        }

        class StocksHeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val tvMarketStatus: TextView = view.findViewById(R.id.tv_market_status)
            private val btnManageStocks: TextView = view.findViewById(R.id.btn_manage_stocks)
            private val fxContainer: LinearLayout = view.findViewById(R.id.fx_rows_container)
            private val container: LinearLayout = view.findViewById(R.id.stocks_rows_container)

            fun bind(
                allStocks: List<StockItem>,
                marketStatus: String,
                marketOpen: Boolean,
                onStockClick: (StockItem) -> Unit,
                onManageStocks: () -> Unit
            ) {
                val ctx = container.context
                when {
                    marketStatus == "休市中" -> {
                        tvMarketStatus.text = "马股行情 · 休市中"
                        tvMarketStatus.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    }
                    marketOpen -> {
                        tvMarketStatus.text = "马股行情 · 交易中"
                        tvMarketStatus.setTextColor(ContextCompat.getColor(ctx, R.color.stock_up))
                    }
                    else -> {
                        tvMarketStatus.text = "马股行情"
                        tvMarketStatus.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    }
                }
                btnManageStocks.setOnClickListener { onManageStocks() }

                val fxItems = allStocks.filter { it.unit == "FX" }
                val equityItems = allStocks.filterNot { it.unit == "FX" }

                // Compact side-by-side FX rate bar at the top (USD/MYR & SGD/MYR)
                fxContainer.removeAllViews()
                if (fxItems.isNotEmpty()) {
                    fxContainer.visibility = View.VISIBLE
                    for ((i, fx) in fxItems.withIndex()) {
                        val cell = LinearLayout(ctx).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener { onStockClick(fx) }
                        }
                        val tvLabel = TextView(ctx).apply {
                            text = fx.name
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                            setTypeface(typeface, android.graphics.Typeface.BOLD)
                        }
                        val tvVal = TextView(ctx).apply {
                            text = "RM ${fx.priceDisplay}"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                            setTypeface(typeface, android.graphics.Typeface.BOLD)
                        }
                        cell.addView(tvLabel)
                        cell.addView(tvVal)
                        fxContainer.addView(cell)

                        if (i < fxItems.lastIndex) {
                            val sep = View(ctx).apply {
                                val density = ctx.resources.displayMetrics.density
                                layoutParams = LinearLayout.LayoutParams(
                                    (1 * density).toInt().coerceAtLeast(1),
                                    LinearLayout.LayoutParams.MATCH_PARENT
                                ).apply {
                                    leftMargin = (8 * density).toInt()
                                    rightMargin = (8 * density).toInt()
                                }
                                setBackgroundColor(ContextCompat.getColor(ctx, R.color.divider_light))
                            }
                            fxContainer.addView(sep)
                        }
                    }
                } else {
                    fxContainer.visibility = View.GONE
                }

                // Equity stock rows (default 5 + user custom watchlist), each clickable
                container.removeAllViews()
                val inflater = LayoutInflater.from(ctx)
                for ((index, stock) in equityItems.withIndex()) {
                    val row = inflater.inflate(R.layout.item_stock_chip, container, false)
                    val tvName = row.findViewById<TextView>(R.id.tv_stock_name)
                    val tvPrice = row.findViewById<TextView>(R.id.tv_stock_price)
                    val tvChange = row.findViewById<TextView>(R.id.tv_stock_change)

                    val customMark = if (stock.isCustom) " ★" else ""
                    tvName.text = "${stock.shortName}$customMark"
                    tvPrice.text = stock.priceDisplay

                    val arrow = when (stock.changeSign) {
                        "up" -> "▲"
                        "down" -> "▼"
                        else -> "•"
                    }
                    val colorRes = when (stock.changeSign) {
                        "up" -> R.color.stock_up
                        "down" -> R.color.stock_down
                        else -> R.color.stock_flat
                    }
                    tvChange.text = "$arrow ${stock.formatChangeWithDiff()}"
                    tvChange.setTextColor(ContextCompat.getColor(ctx, colorRes))

                    row.setOnClickListener { onStockClick(stock) }
                    container.addView(row)
                    if (index < equityItems.lastIndex) {
                        val divider = View(ctx).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                (1 * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(1)
                            )
                            setBackgroundColor(ContextCompat.getColor(ctx, R.color.divider_light))
                        }
                        container.addView(divider)
                    }
                }
            }
        }

        class NewsViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvMeta: TextView = view.findViewById(R.id.tv_news_meta)
            val tvTitle: TextView = view.findViewById(R.id.tv_news_title)
            val ivThumb: ImageView = view.findViewById(R.id.iv_news_thumb)
            val layoutDetail: View = view.findViewById(R.id.layout_news_detail)
            val ivImage: ImageView = view.findViewById(R.id.iv_news_image)
            val tvSummary: TextView = view.findViewById(R.id.tv_news_summary)
            val btnOpenUrl: TextView = view.findViewById(R.id.btn_open_url)
            val btnShare: TextView = view.findViewById(R.id.btn_share)
        }

        companion object {
            private const val VIEW_TYPE_STOCKS_HEADER = 0
            private const val VIEW_TYPE_EMPTY = 1
            private const val VIEW_TYPE_NEWS = 2
            private const val VIEW_TYPE_TOPIC = 3
        }
    }

    companion object {
        private const val TAB_ALL = "全部"
        private const val TAB_HOT = "热点"
        private const val PREFS_UI = "my_news_ui_prefs"
        private const val KEY_EXTRA_LARGE_FONT = "extra_large_font"
        private const val KEY_READ_IDS = "read_news_ids"
    }
}
