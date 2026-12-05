package com.kerenpandi.porttube

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.Executors

/**
 * Mesin autoplay di level player singleton: tetap jalan walau halaman player
 * ditutup dan video berlanjut di mini player.
 */
@UnstableApi
object AutoplayController {

    @Volatile
    var queue: List<StreamInfoItem> = emptyList()
        set(value) {
            field = value
            playedUrls.clear()
        }

    // Video yang sudah diputar dalam satu rangkaian antrian agar tidak berulang.
    private val playedUrls = LinkedHashSet<String>()

    @Volatile
    var currentUrl: String? = null

    // Diisi PlayerActivity saat halaman terbuka; null berarti putar headless.
    @Volatile
    var uiCallback: ((url: String, title: String) -> Unit)? = null

    private var lastHandled = 0L
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun onEnded(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastHandled < 2000L) return
        val prefs = context.getSharedPreferences("porttube_player", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("autoplay_enabled", true)) return
        var next = queue.firstOrNull { it.url.isNotEmpty() && it.url != currentUrl && !playedUrls.contains(it.url) }
        if (next == null && playedUrls.isNotEmpty()) {
            // Semua sudah diputar; mulai siklus baru dari antrian yang tersisa.
            playedUrls.clear()
            next = queue.firstOrNull { it.url.isNotEmpty() && it.url != currentUrl }
        }
        next ?: return
        playedUrls.add(next.url)
        // Konsumsi dari antrian supaya pemutaran berikutnya selalu maju, bukan terkunci di satu video.
        queue = queue.filterNot { it.url == next.url }
        lastHandled = now
        val hook = uiCallback
        if (hook != null) {
            main.post { hook(next.url, next.name) }
        } else {
            startHeadless(context.applicationContext, next)
        }
    }

    private fun startHeadless(context: Context, next: StreamInfoItem) {
        executor.execute {
            try {
                val info = StreamInfo.getInfo(ServiceList.YouTube, next.url)
                main.post { playHeadless(context, info) }
            } catch (e: Exception) {
                AppErrorLog.record(context, "Autoplay", e.message ?: e.toString(), e)
            }
        }
    }

    private fun playHeadless(context: Context, info: StreamInfo) {
        val player = PlayerHolder.current() ?: return
        val prefs = context.getSharedPreferences("porttube_player", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("video_url", info.url)
            .putString("video_title", info.name)
            .putString("video_artist", info.uploaderName)
            .putString("video_thumbnail", info.thumbnails.maxByOrNull { it.height }?.url.orEmpty())
            .putBoolean("mini_player_visible", true)
            .apply()
        currentUrl = info.url

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Linux; Android 12; SM-G991B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)
            .setDefaultRequestProperties(mapOf(
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/"
            ))
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)

        val target = info.videoStreams
            .filter { !it.content.isNullOrEmpty() && !it.isVideoOnly }
            .maxByOrNull { it.height }
        val mediaSource = if (target != null && !target.content.isNullOrEmpty()) {
            val item = MediaItem.Builder().setUri(target.content!!).build()
            ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(item)
        } else if (!info.hlsUrl.isNullOrEmpty()) {
            val item = MediaItem.Builder()
                .setUri(info.hlsUrl)
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .build()
            HlsMediaSource.Factory(dataSourceFactory).createMediaSource(item)
        } else {
            return
        }
        player.setMediaSource(mediaSource)
        player.prepare()
        player.playWhenReady = true
        PlaybackService.start(context, info.name)
    }
}
