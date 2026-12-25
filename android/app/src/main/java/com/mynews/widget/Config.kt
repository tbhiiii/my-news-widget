package com.mynews.widget

import android.content.Context

object Config {
    /**
     * 部署到 GitHub Pages 后，只需将下方这一行改成你的仓库地址即可，例如：
     * "https://zhangsan.github.io/my-news-widget/news.json"
     */
    const val DEFAULT_NEWS_JSON_URL = "https://YOUR_GITHUB_USERNAME.github.io/YOUR_REPO_NAME/news.json"

    private const val PREFS_NAME = "my_news_widget_prefs"
    private const val KEY_NEWS_URL = "news_json_url"

    fun getNewsUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_NEWS_URL, null)?.trim()
        return if (!saved.isNullOrEmpty() && isValidHttpsUrl(saved)) {
            saved
        } else {
            DEFAULT_NEWS_JSON_URL
        }
    }

    fun setNewsUrl(context: Context, url: String): Boolean {
        val trimmed = url.trim()
        if (!isValidHttpsUrl(trimmed)) {
            return false
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_NEWS_URL, trimmed)
            .apply()
        return true
    }

    fun resetNewsUrl(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_NEWS_URL)
            .apply()
    }

    fun isValidHttpsUrl(url: String): Boolean {
        return url.startsWith("https://") && url.length > "https://a.b".length && !url.contains(" ")
    }

    fun isPlaceholderUrl(url: String): Boolean {
        return url.contains("YOUR_GITHUB_USERNAME") || url.contains("YOUR_REPO_NAME")
    }
}
