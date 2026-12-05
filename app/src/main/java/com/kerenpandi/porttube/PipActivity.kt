package com.kerenpandi.porttube

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Build
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.ui.PlayerView
import java.util.IdentityHashMap

/** Explicit system-PiP mode. It is never entered automatically on Home/Back. */
open class PipActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(UiScale.apply(newBase))
    }


    private val savedVisibility = IdentityHashMap<View, Int>()

    fun minimizeToPip(view: View) {
        showMinimizeChoices()
    }

    private fun showMinimizeChoices() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Minimize video")
            .setItems(arrayOf("Minimize di beranda YouTube", "Minimize di luar aplikasi")) { _, which ->
                if (which == 0) minimizeInsideApp() else enterVideoPip()
            }
            .setNegativeButton("Batal", null)
            .let { GlassBlur.show(it) }
    }

    private fun minimizeInsideApp() {
        val activePlayer = PlayerHolder.current() ?: return
        if (!activePlayer.playWhenReady ||
            activePlayer.playbackState == androidx.media3.common.Player.STATE_IDLE ||
            activePlayer.playbackState == androidx.media3.common.Player.STATE_ENDED
        ) return
        getSharedPreferences("porttube_player", MODE_PRIVATE).edit()
            .putBoolean("mini_player_visible", true)
            .apply()
        startActivity(android.content.Intent(this, MainActivity::class.java).apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
        finish()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Deliberately do not enter PiP here. Leaving the app must not trigger it.
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        super.onBackPressed()
    }

    private fun enterVideoPip(): Boolean {
        val activePlayer = PlayerHolder.current() ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            isInPictureInPictureMode ||
            !packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE) ||
            !activePlayer.playWhenReady ||
            activePlayer.playbackState == androidx.media3.common.Player.STATE_IDLE ||
            activePlayer.playbackState == androidx.media3.common.Player.STATE_ENDED
        ) return false
        return try {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        findViewById<PlayerView>(R.id.player_view)?.useController = !isInPictureInPictureMode
        val content = findViewById<ViewGroup>(android.R.id.content) ?: return
        val root = content.getChildAt(0) as? ViewGroup ?: return
        if (isInPictureInPictureMode) {
            savedVisibility.clear()
            for (index in 0 until root.childCount) {
                val child = root.getChildAt(index)
                savedVisibility[child] = child.visibility
                child.visibility = if (child.id == R.id.player_view) View.VISIBLE else View.GONE
            }
        } else {
            for ((view, visibility) in savedVisibility) view.visibility = visibility
            savedVisibility.clear()
        }
    }
}
