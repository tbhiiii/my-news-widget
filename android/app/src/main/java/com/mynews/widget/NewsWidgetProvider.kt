package com.mynews.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class NewsWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        NewsSyncJobService.schedulePeriodicSync(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        NewsSyncJobService.schedulePeriodicSync(context)
        if (appWidgetIds.isEmpty()) return

        val cached = NewsRepository.loadCached(context)
        pushViews(context, appWidgetManager, appWidgetIds, cached, statusText = null)

        val pendingResult = goAsync()
        executor.execute {
            try {
                when (val result = NewsRepository.fetchAndCache(context)) {
                    is NewsRepository.FetchResult.Success -> {
                        pushViews(context, appWidgetManager, appWidgetIds, result.payload, statusText = null)
                    }
                    is NewsRepository.FetchResult.Error -> {
                        pushViews(
                            context,
                            appWidgetManager,
                            appWidgetIds,
                            result.cached,
                            statusText = if (result.cached == null) result.message else null
                        )
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        val cached = NewsRepository.loadCached(context)
        val views = buildRemoteViews(context, appWidgetManager, appWidgetId, cached, statusText = null, timeOverride = null)
        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, NewsWidgetProvider::class.java)
        val ids = manager.getAppWidgetIds(component)
        if (ids.isEmpty()) return

        when (intent.action) {
            ACTION_REFRESH -> {
                val cached = NewsRepository.loadCached(context)
                val cooldownSec = NewsRepository.getRemainingCooldownSeconds(context)
                if (cooldownSec > 0) {
                    val label = if (cached != null) {
                        "${TimeHelper.evaluateFreshness(cached.updatedAt).widgetLabel} (已最新)"
                    } else {
                        context.getString(R.string.label_up_to_date)
                    }
                    pushViews(
                        context,
                        manager,
                        ids,
                        cached,
                        statusText = null,
                        timeOverride = label
                    )
                    return
                }

                NewsRepository.recordManualRefresh(context)
                pushViews(
                    context,
                    manager,
                    ids,
                    cached,
                    statusText = null,
                    timeOverride = context.getString(R.string.label_updating)
                )

                val pendingResult = goAsync()
                executor.execute {
                    try {
                        when (val result = NewsRepository.fetchAndCache(context)) {
                            is NewsRepository.FetchResult.Success -> {
                                pushViews(context, manager, ids, result.payload, statusText = null)
                            }
                            is NewsRepository.FetchResult.Error -> {
                                pushViews(
                                    context,
                                    manager,
                                    ids,
                                    result.cached,
                                    statusText = if (result.cached == null) result.message else null,
                                    timeOverride = if (result.cached != null) "刷新失败" else null
                                )
                            }
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
            ACTION_LOCAL_REDRAW -> {
                val cached = NewsRepository.loadCached(context)
                pushViews(context, manager, ids, cached, statusText = null)
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.mynews.widget.ACTION_REFRESH"
        const val ACTION_LOCAL_REDRAW = "com.mynews.widget.ACTION_LOCAL_REDRAW"
        const val EXTRA_NEWS_ID = "extra_news_id"

        private val executor = Executors.newSingleThreadExecutor()

        private val stockSlotIds = arrayOf(
            intArrayOf(R.id.widget_stock_0, R.id.widget_stock_name_0, R.id.widget_stock_price_0, R.id.widget_stock_chg_0),
            intArrayOf(R.id.widget_stock_1, R.id.widget_stock_name_1, R.id.widget_stock_price_1, R.id.widget_stock_chg_1)
        )

        private val newsRowIds = arrayOf(
            intArrayOf(R.id.widget_news_row_0, R.id.widget_news_text_0, 0),
            intArrayOf(R.id.widget_news_row_1, R.id.widget_news_text_1, R.id.widget_divider_1),
            intArrayOf(R.id.widget_news_row_2, R.id.widget_news_text_2, R.id.widget_divider_2),
            intArrayOf(R.id.widget_news_row_3, R.id.widget_news_text_3, R.id.widget_divider_3)
        )

        fun triggerLocalRedraw(context: Context) {
            val intent = Intent(context, NewsWidgetProvider::class.java).apply {
                action = ACTION_LOCAL_REDRAW
            }
            context.sendBroadcast(intent)
        }

        private fun maxHeadlinesForWidget(manager: AppWidgetManager, widgetId: Int): Int {
            val options = manager.getAppWidgetOptions(widgetId)
            val maxHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            return when {
                maxHeightDp >= 350 -> 4
                maxHeightDp >= 275 -> 3
                else -> 2
            }
        }

        private fun pushViews(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
            payload: NewsPayload?,
            statusText: String?,
            timeOverride: String? = null
        ) {
            for (widgetId in appWidgetIds) {
                val views = buildRemoteViews(context, manager, widgetId, payload, statusText, timeOverride)
                manager.updateAppWidget(widgetId, views)
            }
        }

        private fun formatHeadlineText(context: Context, category: String, title: String): CharSequence {
            val tag = "[$category] "
            val ssb = SpannableStringBuilder(tag).append(title)
            val tagColor = ContextCompat.getColor(context, R.color.text_secondary)
            ssb.setSpan(ForegroundColorSpan(tagColor), 0, tag.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.setSpan(RelativeSizeSpan(0.85f), 0, tag.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return ssb
        }

        private fun formatStockTitle(context: Context, shortName: String, priceDisplay: String): CharSequence {
            val namePart = "$shortName "
            val ssb = SpannableStringBuilder(namePart).append(priceDisplay)
            val nameColor = ContextCompat.getColor(context, R.color.text_secondary)
            ssb.setSpan(ForegroundColorSpan(nameColor), 0, namePart.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.setSpan(RelativeSizeSpan(0.88f), 0, namePart.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return ssb
        }

        private fun buildRemoteViews(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int,
            payload: NewsPayload?,
            statusText: String?,
            timeOverride: String?
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_news)

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                100,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_title, openAppPending)
            views.setOnClickPendingIntent(R.id.widget_stock_bar, openAppPending)

            val refreshIntent = Intent(context, NewsWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                101,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_refresh_area, refreshPending)

            val freshnessInfo = if (payload != null) {
                TimeHelper.evaluateFreshness(payload.updatedAt)
            } else {
                null
            }

            val baseTime = timeOverride ?: freshnessInfo?.widgetLabel ?: "--:--"
            val closedTag = if (timeOverride == null && payload?.marketStatus == "休市中") " · 休市" else ""
            val displayTime = "$baseTime$closedTag"
            val timeColorRes = when {
                timeOverride == "刷新失败" -> R.color.stock_down
                timeOverride != null -> R.color.text_secondary
                freshnessInfo?.freshness == DataFreshness.STALE -> R.color.stock_down
                freshnessInfo?.freshness == DataFreshness.DELAYED -> R.color.status_stale_warn
                else -> R.color.text_secondary
            }
            views.setTextViewText(R.id.widget_updated_time, displayTime)
            views.setTextColor(R.id.widget_updated_time, ContextCompat.getColor(context, timeColorRes))

            // Bind 2 core Malaysian stocks in 2 full-width rows (100% zero truncation)
            val stocks = payload?.stocks.orEmpty()
            for (i in stockSlotIds.indices) {
                val (containerId, nameId, priceId, chgId) = stockSlotIds[i]
                if (i < stocks.size) {
                    val s = stocks[i]
                    views.setViewVisibility(containerId, View.VISIBLE)
                    views.setTextViewText(nameId, s.shortName)
                    views.setTextViewText(priceId, s.priceDisplay)
                    val arrow = when (s.changeSign) {
                        "up" -> "▲"
                        "down" -> "▼"
                        else -> "•"
                    }
                    val colorRes = when (s.changeSign) {
                        "up" -> R.color.stock_up
                        "down" -> R.color.stock_down
                        else -> R.color.stock_flat
                    }
                    views.setTextViewText(chgId, "$arrow ${s.changeDisplay}")
                    views.setTextColor(chgId, ContextCompat.getColor(context, colorRes))
                } else if (payload == null) {
                    views.setViewVisibility(containerId, View.VISIBLE)
                } else {
                    views.setViewVisibility(containerId, View.GONE)
                }
            }

            val headlines = payload?.topHeadlines.orEmpty()
            val effectiveHint = when {
                headlines.isEmpty() -> statusText
                    ?: if (Config.isPlaceholderUrl(Config.getNewsUrl(context))) {
                        context.getString(R.string.label_setup_hint)
                    } else {
                        context.getString(R.string.widget_default_news_1)
                    }
                freshnessInfo?.freshness == DataFreshness.STALE -> "注意：资料已超过 1 天未更新"
                else -> null
            }

            if (effectiveHint != null) {
                views.setViewVisibility(R.id.widget_status_hint, View.VISIBLE)
                views.setTextViewText(R.id.widget_status_hint, effectiveHint)
                views.setOnClickPendingIntent(R.id.widget_status_hint, openAppPending)
            } else {
                views.setViewVisibility(R.id.widget_status_hint, View.GONE)
            }

            val maxRows = maxHeadlinesForWidget(manager, widgetId)
            val visibleCount = minOf(headlines.size, maxRows, newsRowIds.size)

            for (i in newsRowIds.indices) {
                val (rowId, textId, dividerId) = newsRowIds[i]
                if (i < visibleCount) {
                    val item = headlines[i]
                    views.setViewVisibility(rowId, View.VISIBLE)
                    if (dividerId != 0) views.setViewVisibility(dividerId, View.VISIBLE)
                    views.setTextViewText(textId, formatHeadlineText(context, item.category, item.title))

                    val detailIntent = Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra(EXTRA_NEWS_ID, item.id)
                    }
                    val detailPending = PendingIntent.getActivity(
                        context,
                        200 + i,
                        detailIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    views.setOnClickPendingIntent(rowId, detailPending)
                } else {
                    views.setViewVisibility(rowId, View.GONE)
                    if (dividerId != 0) views.setViewVisibility(dividerId, View.GONE)
                }
            }

            return views
        }
    }
}
