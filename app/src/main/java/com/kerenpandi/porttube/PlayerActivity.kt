package com.kerenpandi.porttube

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.util.concurrent.Executors

@UnstableApi
class PlayerActivity : PipActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var progress: View
    private lateinit var errorView: TextView
    private var videoUrl: String? = null
    private var currentUploaderUrl: String? = null
    private var currentVideoId: String = ""
    private var playStateListener: Player.Listener? = null
    private var autoRetryCount = 0
    private val executor = Executors.newSingleThreadExecutor()
    private val historyHandler = Handler(Looper.getMainLooper())
    private var resumePositionMs: Long = 0L
    private val historySaver = object : Runnable {
        override fun run() {
            saveCurrentHistory()
            historyHandler.postDelayed(this, 30_000L)
        }
    }

    private lateinit var btnLike: TextView
    private lateinit var btnSubscribe: TextView
    private lateinit var btnQuality: TextView
    private lateinit var btnAutoplay: TextView
    private var currentInfo: StreamInfo? = null
    private var selectedHeight = -1
    private var fullscreenController: PlayerFullscreenController? = null
    private var gestureController: PlayerGestureController? = null


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4103)
        }

        playerView = findViewById(R.id.player_view)
        titleView = findViewById(R.id.tv_player_title)
        metaView = findViewById(R.id.tv_player_meta)
        progress = findViewById(R.id.player_progress)
        errorView = findViewById(R.id.tv_player_error)

        gestureController = PlayerGestureController(
            activity = this,
            overlay = findViewById(R.id.player_gesture_overlay),
            indicator = findViewById(R.id.gesture_indicator),
            seekBy = { delta -> player?.seekTo((player?.currentPosition ?: 0L) + delta) },
            onToggleController = {
                if (playerView.isControllerFullyVisible) playerView.hideController()
                else playerView.showController()
            }
        )
        playerView.setControllerVisibilityListener(object : PlayerView.ControllerVisibilityListener {
            override fun onVisibilityChanged(visibility: Int) {
                findViewById<View>(R.id.player_gesture_overlay).visibility =
                    if (visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        })

        fullscreenController = PlayerFullscreenController(
            activity = this,
            root = findViewById<ConstraintLayout>(R.id.player_root),
            playerView = playerView,
            fullscreenButton = findViewById(R.id.btn_fullscreen),
            rotateButton = findViewById(R.id.btn_rotate),
            viewsHiddenInFullscreen = listOf(
                findViewById(R.id.btn_minimize),
                titleView,
                metaView,
                findViewById(R.id.action_row),
                findViewById(R.id.btn_channel),
                findViewById(R.id.tv_related_header),
                findViewById(R.id.rv_related),
                progress,
                errorView
            )
        )

        btnLike = findViewById(R.id.btn_like)
        btnSubscribe = findViewById(R.id.btn_subscribe)
        btnQuality = findViewById(R.id.btn_quality)
        btnAutoplay = findViewById(R.id.btn_autoplay)
        btnAutoplay.setOnClickListener { toggleAutoplay() }
        refreshAutoplayUi()
        AutoplayController.uiCallback = { url, title ->
            toast("Autoplay: " + title)
            loadVideo(url)
        }
        btnLike.setOnClickListener { onLikeClicked() }
        findViewById<TextView>(R.id.btn_share).setOnClickListener { onShareClicked() }
        findViewById<TextView>(R.id.btn_download).setOnClickListener { onDownloadClicked() }
        btnSubscribe.setOnClickListener { toggleSubscribe() }
        btnQuality.setOnClickListener { showQualityDialog() }
        findViewById<TextView>(R.id.btn_channel).setOnClickListener { openChannel() }

        handleIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        fullscreenController?.onConfigurationChanged()
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (fullscreenController?.exitFullscreen() == true) return
        super.onBackPressed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        var url = intent.getStringExtra(EXTRA_URL)
        if (url == null) {
            val data = intent.data?.toString()
            if (data != null && (data.contains("youtube.com") || data.contains("youtu.be"))) {
                url = data
            }
        }
        if (url.isNullOrEmpty()) {
            finish()
            return
        }
        titleView.text = intent.getStringExtra(EXTRA_TITLE) ?: ""
        resumePositionMs = intent.getLongExtra(EXTRA_RESUME_POSITION, 0L).coerceAtLeast(0L)
        videoUrl = url
        getSharedPreferences("porttube_player", MODE_PRIVATE).edit()
            .putString("video_url", url)
            .putString("video_title", titleView.text.toString())
            .putBoolean("mini_player_visible", false)
            .apply()
        PlayerHolder.updateSessionActivity(this, url, titleView.text.toString())
        findViewById<View>(R.id.btn_comments).setOnClickListener {
            val canonical = videoUrl?.let { canonicalWatchUrl(it) } ?: videoUrl
            if (canonical != null) {
                val intent = Intent(this, CommentsActivity::class.java)
                intent.putExtra(CommentsActivity.EXTRA_URL, canonical)
                startActivity(intent)
            }
        }
        loadVideo(url)
    }

    private fun loadVideo(url: String) {
        if (executor.isShutdown || isFinishing || isDestroyed) return
        progress.visibility = View.VISIBLE
        errorView.visibility = View.GONE
        executor.execute {
            var error: String? = null
            var info: StreamInfo? = null
            // DNS/jaringan sering drop sesaat: coba ulang ekstraksi 1x sebelum menyerah.
            for (attempt in 0..1) {
                try {
                    info = StreamInfo.getInfo(ServiceList.YouTube, url)
                    break
                } catch (e: ContentNotAvailableException) {
                    error = "Video ini tidak tersedia di YouTube atau dibatasi oleh pemiliknya."
                    break
                } catch (e: Exception) {
                    error = e.message ?: e.toString()
                    if (attempt == 0 && isTransientNetworkError(e)) {
                        AppErrorLog.record(this@PlayerActivity, "Ekstraksi video", "Jaringan gangguan, mencoba ulang...", e)
                        continue
                    }
                    AppErrorLog.record(this@PlayerActivity, "Ekstraksi video", error, e)
                }
            }
            val extractedInfo = info
            if (extractedInfo != null) {
                runOnUiThread {
                    titleView.text = extractedInfo.name
                    currentUploaderUrl = extractedInfo.uploaderUrl
                    getSharedPreferences("porttube_player", MODE_PRIVATE).edit()
                        .putString("video_title", extractedInfo.name)
                        .putString("video_artist", extractedInfo.uploaderName)
                        .putString("video_thumbnail", extractedInfo.thumbnails.maxByOrNull { it.height }?.url.orEmpty())
                        .apply()
                    currentVideoId = videoIdOf(url)
                    AutoplayController.currentUrl = url
                    selectedHeight = getSharedPreferences("porttube_player", MODE_PRIVATE)
                        .getInt("preferred_quality_height", -1)
                    refreshLikeUi()
                    refreshSubscribeUi()
                    val views = if (extractedInfo.viewCount > 0) VideoAdapter.formatViews(extractedInfo.viewCount) + " ditonton" else ""
                    metaView.text = listOfNotNull(extractedInfo.uploaderName, views.ifEmpty { null })
                        .joinToString(" · ")
                    metaView.setOnClickListener {
                        val up = extractedInfo.uploaderUrl
                        if (!up.isNullOrEmpty()) {
                            val intent = Intent(this@PlayerActivity, ChannelActivity::class.java)
                            intent.putExtra(ChannelActivity.EXTRA_URL, up)
                            startActivity(intent)
                        }
                    }
                    WatchHistory.save(this@PlayerActivity, url, extractedInfo.name, resumePositionMs, 0L, extractedInfo.thumbnails.maxByOrNull { it.height }?.url.orEmpty(), extractedInfo.uploaderName)
                    // Start playback immediately; validate related videos in the background.
                    setupPlayer(extractedInfo)
                    if (!executor.isShutdown && !isFinishing && !isDestroyed) {
                        executor.execute {
                            val playableRelatedItems = PlayableVideoFilter.filter(
                                this@PlayerActivity, extractedInfo.relatedItems, "Filter video terkait"
                            )
                            runOnUiThread { setupRelated(playableRelatedItems) }
                        }
                    }
                }
            }
            error?.let { message -> runOnUiThread { showError(message) } }
        }
    }

    private fun isTransientNetworkError(e: Exception): Boolean {
        var cause: Throwable? = e
        while (cause != null) {
            if (cause is java.net.UnknownHostException || cause is java.net.SocketException ||
                cause is java.net.SocketTimeoutException || cause is java.io.IOException
            ) return true
            cause = cause.cause
        }
        return false
    }

    private fun setupPlayer(info: StreamInfo) {
        autoRetryCount = 0
        currentInfo = info
        player = PlayerHolder.get(this)
        playerView.player = player
        // hapus listener lama supaya tidak menumpuk di player singleton
        playStateListener?.let { player?.removeListener(it) }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    autoRetryCount = 0
                }
                if (playbackState == Player.STATE_ENDED) {
                    saveCurrentHistory()
                    PlaybackService.stop(this@PlayerActivity)
                } else if (playbackState == Player.STATE_IDLE) {
                    PlaybackService.stop(this@PlayerActivity)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                AppErrorLog.record(this@PlayerActivity, "Pemutaran video", error.message ?: error.errorCodeName, error)
                if (autoRetryCount < 2) {
                    autoRetryCount++
                    runOnUiThread {
                        val retryPosition = player?.currentPosition?.takeIf { it > 0L } ?: 0L
                        errorView.visibility = View.GONE
                        progress.visibility = View.VISIBLE
                        if (retryPosition > 0L) player?.seekTo(retryPosition)
                        player?.prepare()
                        player?.play()
                    }
                    return
                }
                runOnUiThread {
                    val info = currentInfo
                    if (info != null && selectedHeight > 0) {
                        val failedHeight = selectedHeight
                        selectedHeight = -1
                        resumePositionMs = player?.currentPosition?.takeIf { it > 0L } ?: resumePositionMs
                        autoRetryCount = 0
                        progress.visibility = View.VISIBLE
                        errorView.visibility = View.GONE
                        toast("Kualitas ${failedHeight}p gagal dimuat, memutar dengan Otomatis untuk video ini")
                        setupPlayer(info)
                        return@runOnUiThread
                    }
                    progress.visibility = View.GONE
                    showError("Video gagal diputar (" + error.errorCodeName + "). Coba video lain atau muat ulang.")
                }
            }
        }
        playStateListener = listener
        player?.addListener(listener)
        applyTrackSelectionCap()

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Linux; Android 12; SM-G991B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)
            .setDefaultRequestProperties(mapOf(
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/"
            ))
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        val mediaMetadata = MediaMetadata.Builder()
            .setTitle(info.name)
            .setDisplayTitle(info.name)
            .setArtist(info.uploaderName)
            .setArtworkUri(info.thumbnails.maxByOrNull { it.height }?.url?.let { Uri.parse(it) })
            .build()
        val mediaItem: MediaItem
        val mediaSource: MediaSource

        // Prioritaskan stream progressive yang sudah membawa audio karena paling
        // kompatibel dengan ExoPlayer. HLS/DASH dipakai sebagai fallback (mis. live).
        // Kualitas pilihan pengguna dihormati bila tersedia; resolusi di atas
        // progressive digabung dengan audio terbaik lewat MergingMediaSource.
        val target = resolveTargetStream(
            info.videoStreams.filter { !it.content.isNullOrEmpty() }
        )

        if (target != null) {
            mediaItem = MediaItem.Builder()
                .setUri(target.content)
                .setMediaMetadata(mediaMetadata)
                .build()
            val videoSource = ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(mediaItem)
            mediaSource = if (target.isVideoOnly) {
                val audioStream = info.audioStreams
                    .filter { !it.content.isNullOrEmpty() }
                    .maxByOrNull { it.averageBitrate }
                if (audioStream != null) {
                    val audioItem = MediaItem.Builder()
                        .setUri(audioStream.content)
                        .build()
                    MergingMediaSource(
                        videoSource,
                        ProgressiveMediaSource.Factory(dataSourceFactory)
                            .createMediaSource(audioItem)
                    )
                } else {
                    videoSource
                }
            } else {
                videoSource
            }
            btnQuality.text = if (selectedHeight > 0) "⚙ ${target.height}p" else "⚙ Otomatis"
        } else if (!info.hlsUrl.isNullOrEmpty()) {
            mediaItem = MediaItem.Builder()
                .setUri(info.hlsUrl)
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .setMediaMetadata(mediaMetadata)
                .build()
            mediaSource = HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            btnQuality.text = if (selectedHeight > 0) "⚙ ${selectedHeight}p" else "⚙ Otomatis"
        } else if (!info.dashMpdUrl.isNullOrEmpty()) {
            mediaItem = MediaItem.Builder()
                .setUri(info.dashMpdUrl)
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .setMediaMetadata(mediaMetadata)
                .build()
            mediaSource = DashMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
        } else {
            showError("Tidak ada stream video yang kompatibel untuk diputar")
            return
        }
        btnQuality.visibility = View.VISIBLE

        player?.setMediaSource(mediaSource)
        player?.prepare()
        if (resumePositionMs > 0L) player?.seekTo(resumePositionMs)
        player?.playWhenReady = true
        progress.visibility = View.GONE
        saveCurrentHistory()
        historyHandler.removeCallbacks(historySaver)
        historyHandler.postDelayed(historySaver, 30_000L)
        PlaybackService.start(this, info.name)
    }

    // ===== pemilihan kualitas video =====

    // Batasi resolusi di sisi ExoPlayer; berlaku juga untuk HLS/live dan DASH.
    private fun applyTrackSelectionCap() {
        val active = player ?: return
        active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, if (selectedHeight > 0) selectedHeight else Int.MAX_VALUE)
            .build()
    }

    private fun resolveTargetStream(videoCandidates: List<VideoStream>): VideoStream? {
        val sorted = videoCandidates.sortedBy { it.height }
        return if (selectedHeight > 0) {
            sorted.lastOrNull { it.height <= selectedHeight && it.height > 0 }
                ?: sorted.firstOrNull()
        } else {
            videoCandidates.filter { !it.isVideoOnly }.maxByOrNull { it.height }
        }
    }

    private fun showQualityDialog() {
        val info = currentInfo
        if (info == null) {
            toast("Video belum siap")
            return
        }
        val qualities = LinkedHashMap<Int, VideoStream>()
        info.videoStreams
            .filter { !it.content.isNullOrEmpty() && it.height > 0 }
            .sortedBy { it.height }
            .forEach { qualities[it.height] = it }
        if (qualities.isEmpty()) {
            if (info.hlsUrl.isNullOrEmpty()) {
                toast("Kualitas tidak bisa diubah untuk video ini")
                return
            }
            // Live/HLS: kualitas diatur lewat batasan track ExoPlayer.
            val heights = intArrayOf(144, 240, 360, 480, 720, 1080, 1440, 2160)
            val liveLabels = heights.map { "${it}p" } + "Otomatis"
            val liveChecked = heights.indexOf(selectedHeight).let { if (it >= 0) it else heights.size }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Kualitas video (live)")
                .setSingleChoiceItems(liveLabels.toTypedArray(), liveChecked) { dialog, which ->
                    dialog.dismiss()
                    applyQuality(if (which < heights.size) heights[which] else -1)
                }
                .setNegativeButton("Tutup", null)
                .let { GlassBlur.show(it) }
            return
        }
        val entries = qualities.keys.toList()
        val labels = entries.map { "${it}p" } + "Otomatis (terbaik)"
        val checked = entries.indexOf(selectedHeight).let { if (it >= 0) it else entries.size }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Kualitas video")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                applyQuality(if (which < entries.size) entries[which] else -1)
            }
            .setNegativeButton("Tutup", null)
            .let { GlassBlur.show(it) }
    }

    private fun applyQuality(height: Int) {
        selectedHeight = height
        getSharedPreferences("porttube_player", MODE_PRIVATE).edit()
            .putInt("preferred_quality_height", height)
            .apply()
        val info = currentInfo ?: return
        val position = player?.currentPosition?.takeIf { it > 0L } ?: resumePositionMs
        resumePositionMs = position
        progress.visibility = View.VISIBLE
        setupPlayer(info)
    }

    // ===== aksi ala YouTube: like / share / subscribe / channel =====

    private fun videoIdOf(url: String): String {
        val patterns = listOf("[?&]v=([\\w-]{11})", "youtu\\.be/([\\w-]{11})", "/shorts/([\\w-]{11})")
        for (p in patterns) {
            val m = Regex(p).find(url)
            if (m != null) return m.groupValues[1]
        }
        return ""
    }

    private fun saveCurrentHistory() {
        val active = player ?: return
        val url = videoUrl ?: return
        val position = if (active.playbackState == Player.STATE_ENDED) 0L else active.currentPosition
        val title = titleView.text?.toString().orEmpty()
        val duration = active.duration.takeIf { it > 0L } ?: 0L
        val thumbnail = active.mediaMetadata.artworkUri?.toString().orEmpty()
        val artist = active.mediaMetadata.artist?.toString().orEmpty()
        WatchHistory.save(this, url, title, position, duration, thumbnail, artist)
        if (isLiked() && currentVideoId.isNotEmpty()) {
            FavoriteStore.upsert(
                this,
                FavoriteEntry(
                    videoId = currentVideoId,
                    url = url,
                    title = title,
                    thumbnailUrl = thumbnail,
                    uploaderName = artist,
                    durationMs = duration
                )
            )
        }
    }

    private fun isLiked(): Boolean {
        if (currentVideoId.isEmpty()) return false
        return FavoriteStore.contains(this, currentVideoId)
    }

    private fun refreshLikeUi() {
        btnLike.text = if (isLiked()) "★ Favorit" else "☆ Favorit"
    }

    private fun onLikeClicked() {
        val id = currentVideoId
        if (id.isEmpty()) { toast("Video belum siap"); return }
        val info = currentInfo
        val playerPrefs = getSharedPreferences("porttube_player", MODE_PRIVATE)
        val entry = FavoriteEntry(
            videoId = id,
            url = videoUrl ?: "https://www.youtube.com/watch?v=$id",
            title = info?.name ?: titleView.text?.toString().orEmpty()
                .ifBlank { playerPrefs.getString("video_title", "") ?: id },
            thumbnailUrl = info?.thumbnails?.maxByOrNull { it.height }?.url.orEmpty()
                .ifBlank { playerPrefs.getString("video_thumbnail", "") ?: "" },
            uploaderName = info?.uploaderName ?: playerPrefs.getString("video_artist", "") ?: "",
            durationMs = player?.duration?.takeIf { it > 0L } ?: 0L
        )
        val isNowSaved = FavoriteStore.toggle(this, entry)
        refreshLikeUi()
        toast(if (isNowSaved) "Video disimpan ke Favorit PortTube" else "Video dihapus dari Favorit")
    }
    private fun onDownloadClicked() {
        val info = currentInfo
        if (info == null) {
            toast("Video belum siap")
            return
        }
        val audio = info.audioStreams
            .filter { !it.content.isNullOrEmpty() }
            .maxByOrNull { it.averageBitrate ?: 0 }

        val labels = ArrayList<String>()
        val videoUrls = ArrayList<String>()
        val audioUrls = ArrayList<String?>()
        val ytdlpFlags = ArrayList<Boolean>()

        // Progresif (video+audio satu file) dulu: paling andal.
        info.videoStreams
            .filter { !it.content.isNullOrEmpty() && !it.isVideoOnly }
            .sortedByDescending { it.height }
            .forEach { addDownloadOption(labels, videoUrls, audioUrls, ytdlpFlags, qualityLabel(it), it.content, null) }
        // Video terpisah + audio terbaik: digabung saat diunduh.
        info.videoStreams
            .filter { !it.content.isNullOrEmpty() && it.isVideoOnly }
            .sortedByDescending { it.height }
            .forEach { addDownloadOption(labels, videoUrls, audioUrls, ytdlpFlags, qualityLabel(it), it.content, audio?.content) }
        if (audio?.content != null) {
            addDownloadOption(labels, videoUrls, audioUrls, ytdlpFlags, "Audio saja (m4a)", null, audio.content)
        }

        // Bila extractor tidak memberi URL video sama sekali, tawarkan mesin yt-dlp
        // yang mengekstrak sendiri dari URL halaman watch.
        val hasVideoOption = labels.any { it != "Audio saja (m4a)" }
        if (!hasVideoOption && !videoUrl.isNullOrBlank()) {
            labels.add("Video kualitas terbaik (yt-dlp)")
            videoUrls.add("")
            audioUrls.add(null)
            ytdlpFlags.add(true)
        }

        if (labels.isEmpty()) {
            toast("Video ini tidak punya format unduhan yang didukung")
            return
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Pilih format unduhan")
            .setItems(labels.toTypedArray()) { _, which ->
                val v = videoUrls[which]
                val a = audioUrls[which]
                val watch = videoUrl
                when {
                    ytdlpFlags[which] && watch != null -> DownloadService.startYtDlp(this, info.name, watch)
                    v.isNotEmpty() -> DownloadService.start(this, info.name, v, a, videoUrl)
                    a != null -> DownloadService.startAudio(this, info.name, a)
                }
                toast("Unduhan dimulai \u2014 lihat notifikasi")
            }
            .setNegativeButton("Batal", null)
            .let { GlassBlur.show(it) }
    }

    private fun addDownloadOption(
        labels: ArrayList<String>,
        videoUrls: ArrayList<String>,
        audioUrls: ArrayList<String?>,
        ytdlpFlags: ArrayList<Boolean>,
        label: String,
        videoUrl: String?,
        audioUrl: String?
    ) {
        if (labels.contains(label)) return
        if (videoUrl == null && audioUrl == null) return
        labels.add(label)
        videoUrls.add(videoUrl ?: "")
        audioUrls.add(audioUrl)
        ytdlpFlags.add(false)
    }

    private fun qualityLabel(stream: VideoStream): String {
        if (stream.height > 0) return "${stream.height}p"
        val res = stream.resolution?.trim().takeUnless { it.isNullOrEmpty() } ?: return "video"
        return res
    }

    private fun autoplayPrefs() = getSharedPreferences("porttube_player", MODE_PRIVATE)

    private fun refreshAutoplayUi() {
        val enabled = autoplayPrefs().getBoolean("autoplay_enabled", true)
        btnAutoplay.text = if (enabled) "🔁 Auto: Aktif" else "🔁 Auto: Putus"
    }

    private fun toggleAutoplay() {
        val enabled = !autoplayPrefs().getBoolean("autoplay_enabled", true)
        autoplayPrefs().edit().putBoolean("autoplay_enabled", enabled).apply()
        refreshAutoplayUi()
        toast(if (enabled) "Putar otomatis video berikutnya: aktif" else "Putar otomatis: mati")
    }

    private fun onShareClicked() {
        val url = videoUrl ?: return
        val send = Intent(Intent.ACTION_SEND)
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_TEXT, url)
        startActivity(Intent.createChooser(send, "Bagikan video"))
    }

    private fun subscribePrefs() = getSharedPreferences("porttube_subs", MODE_PRIVATE)

    private fun isSubscribedHere(): Boolean {
        val up = currentUploaderUrl ?: return false
        return SubscriptionStore.contains(this, up)
    }

    private fun refreshSubscribeUi() {
        if (isSubscribedHere()) {
            btnSubscribe.text = "\u2713 DISUBSCRIBE"
            btnSubscribe.setBackgroundResource(R.drawable.bg_btn_dark)
            btnSubscribe.setTextColor(getColor(R.color.text_primary))
        } else {
            btnSubscribe.text = "SUBSCRIBE"
            btnSubscribe.setBackgroundResource(R.drawable.bg_btn_red)
            btnSubscribe.setTextColor(getColor(android.R.color.white))
        }
    }

    private fun toggleSubscribe() {
        val up = currentUploaderUrl
        if (up.isNullOrEmpty()) { toast("Channel belum termuat, coba lagi sebentar"); return }
        val subscribed = SubscriptionStore.toggle(this, up)
        refreshSubscribeUi()
        toast(if (subscribed) "Channel ditambahkan ke Langganan PortTube" else "Channel dihapus dari Langganan PortTube")
    }
    private fun openChannel() {
        val up = currentUploaderUrl
        if (up.isNullOrEmpty()) {
            toast("Channel belum termuat, coba lagi sebentar")
            return
        }
        val intent = Intent(this, ChannelActivity::class.java)
        intent.putExtra(ChannelActivity.EXTRA_URL, up)
        startActivity(intent)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun canonicalWatchUrl(raw: String): String? {
        val patterns = listOf(
            Regex("[?&]v=([A-Za-z0-9_-]{11})"),
            Regex("youtu\\.be/([A-Za-z0-9_-]{11})"),
            Regex("/shorts/([A-Za-z0-9_-]{11})")
        )
        for (p in patterns) {
            val m = p.find(raw)
            if (m != null) return "https://www.youtube.com/watch?v=" + m.groupValues[1]
        }
        return null
    }

    private fun setupRelated(items: List<InfoItem>) {
        val rv = findViewById<RecyclerView>(R.id.rv_related)
        if (rv.adapter == null) {
            rv.layoutManager = LinearLayoutManager(this)
            rv.adapter = VideoAdapter(desktopMode = false) { item ->
                if (item is PlaylistInfoItem) {
                    // playlist belum didukung, abaikan
                } else if (item is ChannelInfoItem) {
                    val intent = Intent(this, ChannelActivity::class.java)
                    intent.putExtra(ChannelActivity.EXTRA_URL, item.url)
                    startActivity(intent)
                } else {
                    val intent = Intent(this, PlayerActivity::class.java)
                    intent.putExtra(EXTRA_URL, item.url)
                    intent.putExtra(EXTRA_TITLE, item.name)
                    startActivity(intent)
                }
            }
        }
        (rv.adapter as VideoAdapter).setItems(items)
        val streamItems = items.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>()
        // Urutkan round-robin per channel supaya autoplay tidak bertahan di satu channel.
        AutoplayController.queue = diversifyByChannel(streamItems)
    }

    private fun diversifyByChannel(items: List<org.schabi.newpipe.extractor.stream.StreamInfoItem>):
        List<org.schabi.newpipe.extractor.stream.StreamInfoItem> {
        val groups = LinkedHashMap<String, MutableList<org.schabi.newpipe.extractor.stream.StreamInfoItem>>()
        for (item in items) {
            groups.getOrPut(item.uploaderName ?: "") { ArrayList() }.add(item)
        }
        val result = ArrayList<org.schabi.newpipe.extractor.stream.StreamInfoItem>(items.size)
        var added = true
        while (added) {
            added = false
            for (group in groups.values) {
                if (group.isNotEmpty()) {
                    result.add(group.removeAt(0))
                    added = true
                }
            }
        }
        return result
    }

    private fun showError(message: String) {
        progress.visibility = View.GONE
        errorView.visibility = View.VISIBLE
        errorView.text = message + "\n\n(Tap untuk coba lagi)"
        errorView.setOnClickListener {
            val url = videoUrl ?: return@setOnClickListener
            autoRetryCount = 0
            loadVideo(url)
        }
    }

    override fun onStop() {
        saveCurrentHistory()
        super.onStop()
    }

    override fun onDestroy() {
        AutoplayController.uiCallback = null
        historyHandler.removeCallbacks(historySaver)
        gestureController?.detach()
        playStateListener?.let { player?.removeListener(it) }
        playStateListener = null
        executor.shutdownNow()
        super.onDestroy()
        playerView.player = null
        val miniPlayerVisible = getSharedPreferences("porttube_player", MODE_PRIVATE)
            .getBoolean("mini_player_visible", false)
        if (isFinishing && !miniPlayerVisible) {
            player?.stop()
            PlaybackService.stop(this)
        }
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_RESUME_POSITION = "extra_resume_position"
    }
}
