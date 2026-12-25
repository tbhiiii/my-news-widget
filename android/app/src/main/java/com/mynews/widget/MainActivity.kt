package com.mynews.widget

import android.content.Intent
import android.net.Uri
import android.os.Bundle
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

        findViewById<TextView>(R.id.btn_refresh).setOnClickListener { refreshFromRemote() }
        findViewById<TextView>(R.id.btn_settings).setOnClickListener { showUrlSettingsDialog() }
        swipeRefresh.setOnRefreshListener { refreshFromRemote() }

        pendingExpandNewsId = intent?.getStringExtra(NewsWidgetProvider.EXTRA_NEWS_ID)

        // Render cached data immediately for instant cold start
        NewsRepository.loadCached(this)?.let { cached ->
            currentPayload = cached
            renderPayload(cached)
        }

        updateTabStyles()
        refreshFromRemote()
    }

    override fun onStart() {
        super.onStart()
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastFetchElapsedMs > 0L && now - lastFetchElapsedMs > 60_000L) {
            refreshFromRemote()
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

    private fun refreshFromRemote() {
        swipeRefresh.isRefreshing = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                NewsRepository.fetchAndCache(applicationContext)
            }
            swipeRefresh.isRefreshing = false
            when (result) {
                is NewsRepository.FetchResult.Success -> {
                    lastFetchElapsedMs = android.os.SystemClock.elapsedRealtime()
                    currentPayload = result.payload
                    tvStatusBanner.visibility = View.GONE
                    renderPayload(result.payload)
                    NewsWidgetProvider.triggerLocalRedraw(applicationContext)
                }
                is NewsRepository.FetchResult.Error -> {
                    tvStatusBanner.visibility = View.VISIBLE
                    tvStatusBanner.text = result.message
                    result.cached?.let {
                        currentPayload = it
                        renderPayload(it)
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
        val timeText = payload.updatedAt.ifEmpty { payload.updatedTimeShort }
        tvUpdatedAt.text = getString(R.string.label_updated_prefix) + timeText
        renderStocks(payload.stocks)
        renderNewsList()
    }

    private fun renderStocks(stocks: List<StockItem>) {
        stocksContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (stock in stocks) {
            val chip = inflater.inflate(R.layout.item_stock_chip, stocksContainer, false)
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

            stocksContainer.addView(chip)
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
                    refreshFromRemote()
                } else {
                    Toast.makeText(this, "请输入正确的 https:// 网址", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("恢复默认") { _, _ ->
                Config.resetNewsUrl(this)
                refreshFromRemote()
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

            val timePart = if (item.publishedAt.isNotEmpty()) " · ${item.publishedAt}" else ""
            holder.tvMeta.text = "[${item.category}] ${item.source}$timePart"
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
