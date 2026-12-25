package com.mynews.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object ImageLoader {
    private const val CHROME_UA =
        "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun load(scope: CoroutineScope, imageView: ImageView, imageUrl: String, articleUrl: String = "") {
        if (!imageUrl.startsWith("https://")) {
            imageView.visibility = View.GONE
            return
        }
        imageView.tag = imageUrl
        val cached = cache.get(imageUrl)
        if (cached != null && !cached.isRecycled) {
            imageView.setImageBitmap(cached)
            imageView.visibility = View.VISIBLE
            return
        }

        imageView.setImageDrawable(null)
        imageView.visibility = View.GONE

        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { fetchSampledBitmap(imageUrl, articleUrl, 720, 440) }
            if (bitmap != null && imageView.tag == imageUrl) {
                cache.put(imageUrl, bitmap)
                imageView.setImageBitmap(bitmap)
                imageView.visibility = View.VISIBLE
            }
        }
    }

    private fun extractReferer(articleUrl: String, imageUrl: String): String {
        val candidate = if (articleUrl.startsWith("https://")) articleUrl else imageUrl
        return try {
            val u = URL(candidate)
            "${u.protocol}://${u.host}/"
        } catch (_: Exception) {
            ""
        }
    }

    private fun fetchSampledBitmap(urlString: String, articleUrl: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            val referer = extractReferer(articleUrl, urlString)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", CHROME_UA)
                setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                if (referer.isNotEmpty()) {
                    setRequestProperty("Referer", referer)
                }
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                android.util.Log.w("ImageLoader", "HTTP ${conn.responseCode} for $urlString")
                return null
            }
            val bytes = conn.inputStream.use { input ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > 4 * 1024 * 1024) return null // cap at 4 MB
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray()
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while ((bounds.outHeight / sampleSize) > reqHeight * 2 || (bounds.outWidth / sampleSize) > reqWidth * 2) {
                sampleSize *= 2
            }

            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
