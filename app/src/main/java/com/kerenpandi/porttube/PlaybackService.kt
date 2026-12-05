package com.kerenpandi.porttube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@UnstableApi
class PlaybackService : MediaSessionService() {

    override fun onCreate() {
        super.onCreate()
        // MUST enter foreground before creating ExoPlayer/MediaSession or doing
        // any other potentially slow initialization. Android's FGS deadline
        // starts as soon as startForegroundService() is requested.
        startPlaybackForeground()

        // Initialize Media3 only after the bootstrap foreground notification
        // has been posted. Media3 can then replace it using the same ID.
        PlayerHolder.get(this)
        val provider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.media_playback_channel)
            .setNotificationId(FOREGROUND_NOTIFICATION_ID)
            .build()
            .apply { setSmallIcon(R.drawable.ic_stat_porttube) }
        setMediaNotificationProvider(provider)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Reassert foreground state immediately for every explicit start request,
        // before MediaSessionService processes the command.
        startPlaybackForeground()
        return super.onStartCommand(intent, flags, startId)
    }
    private fun startPlaybackForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.media_playback_channel),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Kontrol pemutaran PortTube"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val prefs = getSharedPreferences("porttube_player", Context.MODE_PRIVATE)
        val title = prefs.getString("video_title", "PortTube") ?: "PortTube"
        val artist = prefs.getString("video_artist", "Menyiapkan pemutar media") ?: "Menyiapkan pemutar media"
        val openIntent = Intent(this, PlayerActivity::class.java).apply {
            prefs.getString("video_url", null)?.let { putExtra(PlayerActivity.EXTRA_URL, it) }
            putExtra(PlayerActivity.EXTRA_TITLE, title)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            4102,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_stat_porttube)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setStyle(Notification.MediaStyle().setMediaSession(PlayerHolder.session()?.platformToken))
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        PlayerHolder.session()

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = PlayerHolder.current()
        if (player == null || !player.playWhenReady ||
            player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED
        ) stopSelf()
    }

    companion object {
        private const val CHANNEL_ID = "porttube_playback"
        private const val FOREGROUND_NOTIFICATION_ID = 1001

        fun start(context: Context, title: String) {
            val intent = Intent(context, PlaybackService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // Android melarang mulai layanan latar saat aplikasi berada di latar
                // belakang (mis. autoplay). Pemutaran tetap berjalan tanpa layanan.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PlaybackService::class.java))
        }
    }
}
