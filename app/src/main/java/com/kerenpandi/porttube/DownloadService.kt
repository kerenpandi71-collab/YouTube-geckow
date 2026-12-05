package com.kerenpandi.porttube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.OkHttpClient
import okhttp3.Request

class DownloadService : Service() {

    private val client = OkHttpClient.Builder()
        .connectTimeout(Duration.ofSeconds(20))
        .readTimeout(Duration.ofSeconds(120))
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: return stop()
        val url = intent.getStringExtra(EXTRA_URL) ?: return stop()
        val audioUrl = intent.getStringExtra(EXTRA_AUDIO)
        val audioOnly = intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false)
        val watchUrl = intent.getStringExtra(EXTRA_WATCH)
        val ytdlpOnly = intent.getBooleanExtra(EXTRA_YTDLP_ONLY, false)
        val key = downloadKey(title, url)
        if (activeDownloads.containsKey(key)) {
            stop()
            return START_NOT_STICKY
        }
        val notificationId = 2000 + (key.hashCode() and 0x7FFFFF)
        activeDownloads[key] = notificationId

        startForegroundSafe(notificationId, buildProgressNotification(title))

        Thread {
            var success = false
            try {
                success = runDownload(url, title, notificationId, audioUrl, audioOnly, watchUrl, ytdlpOnly)
            } catch (e: Exception) {
                AppErrorLog.record(this, "Unduh video", e.message ?: e.toString(), e)
            }
            activeDownloads.remove(key)
            notifyFinished(title, notificationId, success)
            if (activeDownloads.isEmpty()) stopSelf()
        }.start()

        return START_NOT_STICKY
    }

    private fun stop(): Int {
        stopSelf()
        return START_NOT_STICKY
    }

    private fun runDownload(url: String, title: String, notificationId: Int, audioUrl: String?, audioOnly: Boolean, watchUrl: String?, ytdlpOnly: Boolean): Boolean {
        val dir = appDir()
        if (audioOnly) return downloadSingle(url, title, notificationId, "m4a")
        if (ytdlpOnly) {
            if (watchUrl.isNullOrBlank()) return false
            val file = runWithYtDlp(watchUrl, title, notificationId, dir, "best[height<=1080][ext=mp4]/best[ext=mp4]/best")
                ?: return false
            publishToGallery(file, safeName(title))
            return file.length() > 0L
        }
        // Video progresif: unduh langsung URL stream dulu (paling cepat & andal);
        // yt-dlp dari URL halaman watch hanya sebagai jaring pengaman.
        if (audioUrl.isNullOrBlank()) {
            if (downloadSingle(url, title, notificationId)) return true
            if (!watchUrl.isNullOrBlank()) {
                runWithYtDlp(watchUrl, title, notificationId, dir, "best[height<=1080][ext=mp4]/best[ext=mp4]/best")?.let { file ->
                    publishToGallery(file, safeName(title))
                    return file.length() > 0L
                }
            }
            return false
        }
        // Video adaptif: unduh terpisah lalu gabung MediaMuxer; bila gagal,
        // cadangan yt-dlp ambil format tunggal terbaik (kualitas bisa lebih rendah, tapi jalan).
        if (downloadAndMux(url, audioUrl, title, notificationId)) return true
        if (!watchUrl.isNullOrBlank()) {
            runWithYtDlp(watchUrl, title, notificationId, dir, "best[height<=1080][ext=mp4]/best[ext=mp4]/best")?.let { file ->
                publishToGallery(file, safeName(title))
                return file.length() > 0L
            }
        }
        return false
    }

    private fun runWithYtDlp(url: String, title: String, notificationId: Int, dir: File, format: String): File? {
        return try {
            val safe = safeName(title)
            val request = YoutubeDLRequest(url).apply {
                addOption("-o", File(dir, "$safe.%(ext)s").absolutePath)
                addOption("-f", format)
                addOption("--no-mtime")
                addOption("--no-playlist")
                addOption("--retries", "3")
                addOption("--fragment-retries", "3")
            }
            YoutubeDL.getInstance().execute(request) { progress, _, _ ->
                val percent = progress.toInt().coerceIn(0, 99)
                updateProgress(title, notificationId, percent, 0L)
            }
            File(dir, "$safe.mp4").takeIf { it.exists() && it.length() > 0L }
                ?: dir.listFiles { f -> f.name.startsWith(safe) && f.extension == "mp4" }
                    ?.maxByOrNull { it.lastModified() }
                ?: dir.listFiles { f -> f.name.startsWith(safe) }
                    ?.maxByOrNull { it.lastModified() }
        } catch (e: Exception) {
            AppErrorLog.record(this, "Unduh yt-dlp", e.message ?: e.toString(), e)
            null
        }
    }

    private fun downloadSingle(url: String, title: String, notificationId: Int, ext: String = "mp4"): Boolean {
        val dir = appDir()
        val target = nextFile(dir, safeName(title) + "." + ext)
        val partial = File(dir, target.name + ".part")
        fetchToFile(url, partial) { pct, written ->
            updateProgress(title, notificationId, pct.coerceIn(0, 99), written)
        }
        if (!partial.renameTo(target)) {
            partial.copyTo(target, overwrite = true)
            partial.delete()
        }
        publishToGallery(target, safeName(title))
        return target.exists() && target.length() > 0L
    }

    private fun downloadAndMux(videoUrl: String, audioUrl: String, title: String, notificationId: Int): Boolean {
        val cache = cacheDir
        val videoPart = File(cache, "dl_video_${System.currentTimeMillis()}.part")
        val audioPart = File(cache, "dl_audio_${System.currentTimeMillis()}.part")
        val muxed = File(cache, "dl_mux_${System.currentTimeMillis()}.mp4")
        try {
            fetchToFile(videoUrl, videoPart) { pct, written ->
                updateProgress(title, notificationId, pct * 70 / 100, written)
            }
            updateProgress(title, notificationId, 70, videoPart.length())
            fetchToFile(audioUrl, audioPart) { pct, written ->
                updateProgress(title, notificationId, 70 + pct * 15 / 100, written)
            }
            updateProgress(title, notificationId, 85, audioPart.length())

            muxed.delete()
            if (!mux(videoPart.absolutePath, audioPart.absolutePath, muxed.absolutePath)) {
                throw IllegalStateException("Gagal menggabungkan audio dan video")
            }
            updateProgress(title, notificationId, 95, muxed.length())

            val dir = appDir()
            val target = nextFile(dir, safeName(title) + ".mp4")
            muxed.copyTo(target, overwrite = true)
            publishToGallery(target, safeName(title))
            return target.length() > 0L
        } finally {
            videoPart.delete()
            audioPart.delete()
            muxed.delete()
        }
    }

    private fun mux(videoPath: String, audioPath: String, outPath: String): Boolean {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(videoPath)
            audioExtractor.setDataSource(audioPath)

            var videoTrack = -1
            var audioTrack = -1
            for (i in 0 until videoExtractor.trackCount) {
                if (videoExtractor.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    videoTrack = i
                }
            }
            for (i in 0 until audioExtractor.trackCount) {
                if (audioExtractor.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i
                }
            }
            if (videoTrack < 0) return false

            muxer = MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoExtractor.selectTrack(videoTrack)
            val muxVideo = muxer.addTrack(videoExtractor.getTrackFormat(videoTrack))
            var muxAudio = -1
            if (audioTrack >= 0) {
                audioExtractor.selectTrack(audioTrack)
                muxAudio = muxer.addTrack(audioExtractor.getTrackFormat(audioTrack))
            }
            muxer.start()
            if (muxAudio >= 0) {
                copyInterleaved(videoExtractor, muxer, muxVideo, audioExtractor, muxAudio)
            } else {
                copySamples(videoExtractor, muxer, muxVideo)
            }
            return true
        } catch (e: Exception) {
            AppErrorLog.record(this, "Gabung unduhan", e.message ?: e.toString(), e)
            return false
        } finally {
            try { muxer?.stop() } catch (_: Exception) { }
            try { muxer?.release() } catch (_: Exception) { }
            videoExtractor.release()
            audioExtractor.release()
        }
    }

    private fun copySamples(extractor: MediaExtractor, muxer: MediaMuxer, track: Int) {
        val buffer = ByteBuffer.allocate(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
            muxer.writeSampleData(track, buffer, info)
            extractor.advance()
        }
    }

    /**
     * MediaMuxer expects samples from each track in timestamp order.
     * Interleave audio/video instead of writing the complete video track first.
     */
    private fun copyInterleaved(
        video: MediaExtractor,
        muxer: MediaMuxer,
        videoTrack: Int,
        audio: MediaExtractor,
        audioTrack: Int
    ) {
        val videoBuffer = ByteBuffer.allocate(4 * 1024 * 1024)
        val audioBuffer = ByteBuffer.allocate(4 * 1024 * 1024)
        val videoInfo = MediaCodec.BufferInfo()
        val audioInfo = MediaCodec.BufferInfo()
        var videoDone = false
        var audioDone = false

        while (!videoDone || !audioDone) {
            val videoTime = if (videoDone) Long.MAX_VALUE else video.sampleTime
            val audioTime = if (audioDone) Long.MAX_VALUE else audio.sampleTime

            if (videoTime <= audioTime) {
                videoBuffer.clear()
                val size = video.readSampleData(videoBuffer, 0)
                if (size < 0) {
                    videoDone = true
                } else {
                    videoInfo.set(0, size, video.sampleTime, video.sampleFlags)
                    muxer.writeSampleData(videoTrack, videoBuffer, videoInfo)
                    video.advance()
                    if (video.sampleTime < 0L) videoDone = true
                }
            } else {
                audioBuffer.clear()
                val size = audio.readSampleData(audioBuffer, 0)
                if (size < 0) {
                    audioDone = true
                } else {
                    audioInfo.set(0, size, audio.sampleTime, audio.sampleFlags)
                    muxer.writeSampleData(audioTrack, audioBuffer, audioInfo)
                    audio.advance()
                    if (audio.sampleTime < 0L) audioDone = true
                }
            }
        }
    }

    private fun fetchToFile(url: String, target: File, onProgress: (Int, Long) -> Unit) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Server merespons ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("Respons kosong")
            val total = body.contentLength()
            var written = 0L
            var lastPercent = -10
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            val percent = (written * 100 / total).toInt()
                            if (percent >= lastPercent + 5) {
                                lastPercent = percent
                                onProgress(percent, written)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun appDir(): File {
        val dir = File(
            getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir,
            "PortTube"
        )
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun safeName(title: String): String =
        title.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim().take(80).ifBlank { "video" }

    private fun nextFile(dir: File, name: String): File {
        val base = if (name.contains('.')) name.substringBeforeLast('.') else name
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var target = File(dir, name)
        var suffix = 1
        while (target.exists()) {
            target = File(dir, "$base ($suffix)$ext")
            suffix++
        }
        return target
    }

    private fun publishToGallery(file: File, displayName: String) {
        if (Build.VERSION.SDK_INT < 29) return
        try {
            val isAudio = file.extension == "m4a"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (isAudio) "audio/mp4" else "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, (if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/PortTube")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(
                if (isAudio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: return
            contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            contentResolver.update(uri, done, null, null)
        } catch (e: Exception) {
            AppErrorLog.record(this, "Simpan ke galeri", e.message ?: e.toString(), e)
        }
    }

    private fun updateProgress(title: String, notificationId: Int, percent: Int, written: Long) {
        val sizeText = if (written > 0L) " (" + formatSize(written) + ")" else ""
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_porttube)
            .setContentTitle("Mengunduh: $title")
            .setContentText("$percent%$sizeText")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        notifyCompat(notificationId, notification)
    }

    private fun buildProgressNotification(title: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_porttube)
            .setContentTitle("Mengunduh: $title")
            .setContentText("Menyiapkan unduhan…")
            .setProgress(100, 0, true)
            .setOngoing(true)
            .build()

    private fun notifyFinished(title: String, notificationId: Int, success: Boolean) {
        val location = if (Build.VERSION.SDK_INT >= 29) "Galeri (Movies/PortTube)" else "folder PortTube"
        val text = if (success) "Selesai — tersimpan di $location" else "Gagal mengunduh"
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_porttube)
            .setContentTitle(if (success) "Unduhan selesai" else "Unduhan gagal")
            .setContentText("$title — $text")
            .setAutoCancel(true)
            .build()
        notifyCompat(notificationId, notification)
    }

    private fun startForegroundSafe(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                id,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(id, notification)
        }
    }

    private fun notifyCompat(id: Int, notification: Notification) {
        getSystemService(NotificationManager::class.java).notify(id, notification)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.download_channel),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Progres unduhan video PortTube"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun formatSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) "%.2f GB".format(mb / 1024.0) else "%.1f MB".format(mb)
    }

    companion object {
        private const val CHANNEL_ID = "porttube_downloads"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_AUDIO = "extra_audio"
        private const val EXTRA_AUDIO_ONLY = "extra_audio_only"
        private const val EXTRA_WATCH = "extra_watch_url"
        private const val EXTRA_YTDLP_ONLY = "extra_ytdlp_only"
        private val activeDownloads = ConcurrentHashMap<String, Int>()

        private fun downloadKey(title: String, url: String) = "$title|${url.hashCode()}"

        fun start(context: Context, title: String, url: String, audioUrl: String?, watchUrl: String? = null) {
            val intent = Intent(context, DownloadService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_AUDIO, audioUrl)
                putExtra(EXTRA_WATCH, watchUrl)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startYtDlp(context: Context, title: String, watchUrl: String) {
            val intent = Intent(context, DownloadService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_URL, watchUrl)
                putExtra(EXTRA_WATCH, watchUrl)
                putExtra(EXTRA_YTDLP_ONLY, true)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startAudio(context: Context, title: String, url: String) {
            val intent = Intent(context, DownloadService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_AUDIO_ONLY, true)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
