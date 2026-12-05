package com.kerenpandi.porttube

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession

/**
 * Singleton player and MediaSession shared by the app and Android system controls.
 */
object PlayerHolder {
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null

    fun get(context: Context): ExoPlayer {
        val existing = player
        if (existing != null) return existing

        val appContext = context.applicationContext
        val created = ExoPlayer.Builder(appContext).build()
        created.setAudioAttributes(AudioAttributes.DEFAULT, true)
        player = created
        created.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    AutoplayController.onEnded(appContext)
                }
            }
        })

        val prefs = appContext.getSharedPreferences("porttube_player", Context.MODE_PRIVATE)
        val openPlayer = Intent(appContext, PlayerActivity::class.java).apply {
            prefs.getString("video_url", null)?.let { putExtra(PlayerActivity.EXTRA_URL, it) }
            putExtra(PlayerActivity.EXTRA_TITLE, prefs.getString("video_title", ""))
        }
        val sessionActivity = PendingIntent.getActivity(
            appContext,
            4102,
            openPlayer,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        session = MediaSession.Builder(appContext, created)
            .setSessionActivity(sessionActivity)
            .build()
        return created
    }

    fun updateSessionActivity(context: Context, url: String, title: String) {
        val appContext = context.applicationContext
        val intent = Intent(appContext, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_URL, url)
            putExtra(PlayerActivity.EXTRA_TITLE, title)
        }
        PendingIntent.getActivity(
            appContext,
            4102,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun current(): ExoPlayer? = player
    fun session(): MediaSession? = session

    fun release() {
        session?.release()
        session = null
        player?.release()
        player = null
    }
}
