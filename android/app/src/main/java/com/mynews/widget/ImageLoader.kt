package com.mynews.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object ImageLoader {
    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun load(scope: CoroutineScope, imageView: ImageView, url: String) {
        if (!url.startsWith("https://")) {
            imageView.visibility = android.view.View.GONE
            return
        }
        imageView.tag = url
        val cached = cache.get(url)
        if (cached != null && !cached.isRecycled) {
            imageView.setImageBitmap(cached)
            imageView.visibility = android.view.View.VISIBLE
            return
        }

        imageView.setImageDrawable(null)
        imageView.visibility = android.view.View.GONE

        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { fetchSampledBitmap(url, 800, 480) }
            if (bitmap != null && imageView.tag == url) {
                cache.put(url, bitmap)
                imageView.setImageBitmap(bitmap)
                imageView.visibility = android.view.View.VISIBLE
            }
        }
    }

    private fun fetchSampledBitmap(urlString: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MalaysiaNewsWidget/1.0")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val bytes = conn.inputStream.use { input ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > 2 * 1024 * 1024) return null // cap at 2 MB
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
