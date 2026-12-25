package com.mynews.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class NewsWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return

        // Show cached content immediately while refreshing in background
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

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, NewsWidgetProvider::class.java)
        val ids = manager.getAppWidgetIds(component)
        if (ids.isEmpty()) return

        when (intent.action) {
            ACTION_REFRESH -> {
                val cached = NewsRepository.loadCached(context)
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
                                    statusText = if (result.cached == null) result.message else null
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
            intArrayOf(R.id.widget_stock_0, R.id.widget_stock_name_0, R.id.widget_stock_chg_0),
            intArrayOf(R.id.widget_stock_1, R.id.widget_stock_name_1, R.id.widget_stock_chg_1),
            intArrayOf(R.id.widget_stock_2, R.id.widget_stock_name_2, R.id.widget_stock_chg_2)
        )

        private val newsRowIds = arrayOf(
            intArrayOf(R.id.widget_news_row_0, R.id.widget_news_text_0, 0),
            intArrayOf(R.id.widget_news_row_1, R.id.widget_news_text_1, R.id.widget_divider_1),
            intArrayOf(R.id.widget_news_row_2, R.id.widget_news_text_2, R.id.widget_divider_2),
            intArrayOf(R.id.widget_news_row_3, R.id.widget_news_text_3, R.id.widget_divider_3),
            intArrayOf(R.id.widget_news_row_4, R.id.widget_news_text_4, R.id.widget_divider_4)
        )

        fun triggerLocalRedraw(context: Context) {
            val intent = Intent(context, NewsWidgetProvider::class.java).apply {
                action = ACTION_LOCAL_REDRAW
            }
            context.sendBroadcast(intent)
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
                val views = buildRemoteViews(context, payload, statusText, timeOverride)
                manager.updateAppWidget(widgetId, views)
            }
        }

        private fun buildRemoteViews(
            context: Context,
            payload: NewsPayload?,
            statusText: String?,
            timeOverride: String?
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_news)

            // Header title -> open MainActivity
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

            // Top-right time + refresh icon -> explicit broadcast to refresh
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

            val displayTime = timeOverride ?: payload?.updatedTimeShort ?: "--:--"
            views.setTextViewText(R.id.widget_updated_time, displayTime)

            // Bind up to 3 core Malaysian stocks (Malaysian style: green up, red down)
            val stocks = payload?.stocks.orEmpty()
            for (i in stockSlotIds.indices) {
                val (containerId, nameId, chgId) = stockSlotIds[i]
                if (i < stocks.size) {
                    val s = stocks[i]
                    views.setViewVisibility(containerId, View.VISIBLE)
                    views.setTextViewText(nameId, "${s.shortName} ${s.priceDisplay}")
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

            // Bind status hint or headlines
            val headlines = payload?.topHeadlines.orEmpty()
            if (headlines.isEmpty()) {
                val hint = statusText
                    ?: if (Config.isPlaceholderUrl(Config.getNewsUrl(context))) {
                        context.getString(R.string.label_setup_hint)
                    } else {
                        context.getString(R.string.widget_default_news_1)
                    }
                views.setViewVisibility(R.id.widget_status_hint, View.VISIBLE)
                views.setTextViewText(R.id.widget_status_hint, hint)
                views.setOnClickPendingIntent(R.id.widget_status_hint, openAppPending)
            } else {
                views.setViewVisibility(R.id.widget_status_hint, View.GONE)
            }

            for (i in newsRowIds.indices) {
                val (rowId, textId, dividerId) = newsRowIds[i]
                if (i < headlines.size) {
                    val item = headlines[i]
                    views.setViewVisibility(rowId, View.VISIBLE)
                    if (dividerId != 0) views.setViewVisibility(dividerId, View.VISIBLE)
                    views.setTextViewText(textId, "[${item.category}] ${item.title}")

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
