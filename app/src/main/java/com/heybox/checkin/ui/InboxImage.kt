package com.heybox.checkin.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.Ink
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 公告配图：只做最小够用的 https 图片加载，不引入图片库。
 *
 * - 只在展开公告时加载，按卡片宽度显示；
 * - 只读 https、限 5 MB、按最大边 1600px 采样，避免大图把内存打爆；
 * - 一张图加载完放内存缓存，收起再展开不重复下载。
 */
@Composable
internal fun InboxRemoteImage(url: String) {
    val state by produceState<InboxImageState>(
        initialValue = InboxImages.cached(url)?.let { InboxImageState.Ready(it) } ?: InboxImageState.Loading,
        key1 = url,
    ) {
        if (value is InboxImageState.Ready) return@produceState
        value = withContext(Dispatchers.IO) {
            InboxImages.load(url)?.let { InboxImageState.Ready(it) } ?: InboxImageState.Failed
        }
    }
    val shape = RoundedCornerShape(14.dp)
    when (val current = state) {
        is InboxImageState.Ready -> Image(
            bitmap = current.bitmap.asImageBitmap(),
            contentDescription = "公告图片",
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape),
            contentScale = ContentScale.FillWidth,
        )

        InboxImageState.Loading -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(shape)
                .background(Ink.raised.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "图片加载中…",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
        }

        InboxImageState.Failed -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .clip(shape)
                .background(Ink.raised.copy(alpha = 0.55f))
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "图片加载失败",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
        }
    }
}

private sealed interface InboxImageState {
    data object Loading : InboxImageState
    data class Ready(val bitmap: Bitmap) : InboxImageState
    data object Failed : InboxImageState
}

private object InboxImages {

    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val MAX_DIMEN = 1_600

    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8L).coerceIn(4L * 1024 * 1024, 16L * 1024 * 1024).toInt(),
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun cached(url: String): Bitmap? = cache.get(url)

    fun load(url: String): Bitmap? {
        cache.get(url)?.let { return it }
        val bytes = read(url) ?: return null
        val bitmap = decode(bytes) ?: return null
        cache.put(url, bitmap)
        return bitmap
    }

    private fun read(url: String): ByteArray? = runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "heybox-checkin")
            setRequestProperty("Accept", "image/*")
        }
        try {
            require(connection.responseCode in 200..299)
            val declared = connection.contentLengthLong
            if (declared > MAX_BYTES) return null
            val out = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_BYTES) return null
                    out.write(buffer, 0, read)
                }
            }
            out.toByteArray()
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun decode(bytes: ByteArray): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_DIMEN || bounds.outHeight / sample > MAX_DIMEN) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }.getOrNull()
}