package com.mynews.widget

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var tvUpdatedAt: TextView
    private lateinit var tvStatusBanner: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var stocksContainer: LinearLayout
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var recyclerNews: RecyclerView

    private lateinit var tabViews: Map<String, TextView>
    private lateinit var newsAdapter: NewsAdapter

    private var currentPayload: NewsPayload? = null
    private var selectedCategory: String = TAB_ALL
    private var pendingExpandNewsId: String? = null
    private var lastFetchElapsedMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val rootView = findViewById<View>(R.id.main_root)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        tvUpdatedAt = findViewById(R.id.tv_updated_at)
        tvStatusBanner = findViewById(R.id.tv_status_banner)
        tvEmpty = findViewById(R.id.tv_empty)
        stocksContainer = findViewById(R.id.stocks_container)
        swipeRefresh = findViewById(R.id.swipe_refresh)
        recyclerNews = findViewById(R.id.recycler_news)

        tabViews = linkedMapOf(
            TAB_ALL to findViewById(R.id.tab_all),
            "政治" to findViewById(R.id.tab_politics),
            "财经" to findViewById(R.id.tab_finance),
            "股票" to findViewById(R.id.tab_stocks),
            "社会" to findViewById(R.id.tab_society)
        )

        newsAdapter = NewsAdapter { url -> openExternalBrowser(url) }
        recyclerNews.layoutManager = LinearLayoutManager(this)
        recyclerNews.adapter = newsAdapter

        for ((category, view) in tabViews) {
            view.setOnClickListener { selectCategory(category) }
        }

        findViewById<TextView>(R.id.btn_refresh).setOnClickListener { manualRefresh() }
        // Long-press title to open URL settings (prevents accidental taps by elders)
        findViewById<TextView>(R.id.tv_app_title).setOnLongClickListener {
            showUrlSettingsDialog()
            true
        }
        swipeRefresh.setOnRefreshListener { manualRefresh() }

        pendingExpandNewsId = intent?.getStringExtra(NewsWidgetProvider.EXTRA_NEWS_ID)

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

    private fun selectCategory(category: String) {
        selectedCategory = category
        updateTabStyles()
        renderNewsList()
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
            Toast.makeText(this, "刚刚已更新，请等 ${remaining} 秒后再试", Toast.LENGTH_SHORT).show()
            return
        }
        NewsRepository.recordManualRefresh(this)
        refreshFromRemote(isManual = true)
    }

    private fun refreshFromRemote(isManual: Boolean) {
        swipeRefresh.isRefreshing = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                NewsRepository.fetchAndCache(applicationContext)
            }
            swipeRefresh.isRefreshing = false
            when (result) {
                is NewsRepository.FetchResult.Success -> {
                    lastFetchElapsedMs = SystemClock.elapsedRealtime()
                    currentPayload = result.payload
                    renderPayload(result.payload)
                    NewsWidgetProvider.triggerLocalRedraw(applicationContext)
                    if (isManual) {
                        Toast.makeText(this@MainActivity, "已更新至最新内容", Toast.LENGTH_SHORT).show()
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

        renderStocks(payload.stocks)
        renderNewsList()
    }

    private fun renderStocks(stocks: List<StockItem>) {
        stocksContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)
        val density = resources.displayMetrics.density
        val gapPx = (8 * density).toInt()

        var i = 0
        while (i < stocks.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = gapPx
                }
            }

            for (col in 0 until 2) {
                val idx = i + col
                if (idx < stocks.size) {
                    val stock = stocks[idx]
                    val chip = inflater.inflate(R.layout.item_stock_chip, row, false)
                    val lp = chip.layoutParams as LinearLayout.LayoutParams
                    if (col == 0) lp.rightMargin = gapPx / 2 else lp.leftMargin = gapPx / 2
                    chip.layoutParams = lp

                    val tvName = chip.findViewById<TextView>(R.id.tv_stock_name)
                    val tvPrice = chip.findViewById<TextView>(R.id.tv_stock_price)
                    val tvChange = chip.findViewById<TextView>(R.id.tv_stock_change)

                    tvName.text = stock.shortName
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
                    val staleMark = if (stock.stale) " (休市)" else ""
                    tvChange.text = "$arrow ${stock.changeDisplay}$staleMark"
                    tvChange.setTextColor(ContextCompat.getColor(this, colorRes))

                    row.addView(chip)
                } else {
                    val spacer = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                            leftMargin = gapPx / 2
                        }
                    }
                    row.addView(spacer)
                }
            }
            stocksContainer.addView(row)
            i += 2
        }
    }

    private fun renderNewsList() {
        val payload = currentPayload
        if (payload == null) {
            newsAdapter.submitList(emptyList(), null)
            tvEmpty.visibility = View.VISIBLE
            return
        }

        val items = if (selectedCategory == TAB_ALL) {
            payload.allUniqueNews()
        } else {
            payload.categories[selectedCategory].orEmpty()
        }

        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        val expandId = pendingExpandNewsId
        newsAdapter.submitList(items, expandId)
        if (!expandId.isNullOrEmpty()) {
            val pos = items.indexOfFirst { it.id == expandId }
            if (pos >= 0) {
                recyclerNews.scrollToPosition(pos)
                pendingExpandNewsId = null
            }
        }
    }

    private fun openExternalBrowser(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            Toast.makeText(this, "无效的文章链接", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "未找到可用的浏览器", Toast.LENGTH_SHORT).show()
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
        private val onOpenUrl: (String) -> Unit
    ) : RecyclerView.Adapter<NewsAdapter.NewsViewHolder>() {

        private var items: List<NewsItem> = emptyList()
        private var expandedId: String? = null

        fun submitList(newItems: List<NewsItem>, expandTargetId: String?) {
            items = newItems
            if (!expandTargetId.isNullOrEmpty()) {
                expandedId = expandTargetId
            }
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NewsViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_news, parent, false)
            return NewsViewHolder(view)
        }

        override fun onBindViewHolder(holder: NewsViewHolder, position: Int) {
            val item = items[position]
            val isExpanded = item.id == expandedId

            val compactTime = TimeHelper.compactDateTime(item.publishedAt)
            val timePart = if (compactTime.isNotEmpty()) " · $compactTime" else ""
            val hotPart = if (item.clusterCount >= 2) " · ${item.clusterCount}家报道" else ""
            holder.tvMeta.text = "[${item.category}] ${item.source}$timePart$hotPart"
            holder.tvTitle.text = item.title
            holder.tvSummary.text = item.summary
            holder.layoutDetail.visibility = if (isExpanded) View.VISIBLE else View.GONE

            holder.itemView.setOnClickListener {
                expandedId = if (isExpanded) null else item.id
                notifyDataSetChanged()
            }
            holder.btnOpenUrl.setOnClickListener { onOpenUrl(item.url) }
        }

        override fun getItemCount(): Int = items.size

        class NewsViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvMeta: TextView = view.findViewById(R.id.tv_news_meta)
            val tvTitle: TextView = view.findViewById(R.id.tv_news_title)
            val layoutDetail: View = view.findViewById(R.id.layout_news_detail)
            val tvSummary: TextView = view.findViewById(R.id.tv_news_summary)
            val btnOpenUrl: TextView = view.findViewById(R.id.btn_open_url)
        }
    }

    companion object {
        private const val TAB_ALL = "全部"
    }
}
