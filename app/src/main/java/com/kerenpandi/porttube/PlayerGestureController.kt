package com.kerenpandi.porttube

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.TextView
import kotlin.math.abs

/**
 * YouTube-style touch gestures on top of the player surface:
 * single tap toggles the controller, double tap seeks +-10s,
 * vertical drag on the left/right half changes brightness/volume.
 */
class PlayerGestureController(
    private val activity: Activity,
    private val overlay: View,
    private val indicator: TextView,
    private val seekBy: (Long) -> Unit,
    private val onToggleController: () -> Unit
) {
    private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private val touchSlop = ViewConfiguration.get(overlay.context).scaledTouchSlop
    private val handler = Handler(Looper.getMainLooper())
    private var downX = 0f
    private var downY = 0f
    private var mode: Mode? = null
    private var brightnessStart = 0f
    private var volumeStart = 0
    private var lastTapTime = 0L
    private var lastTapX = 0f

    private enum class Mode { BRIGHTNESS, VOLUME }

    init {
        overlay.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    mode = null
                    brightnessStart = activity.window.attributes.screenBrightness
                        .let { if (it < 0f) 0.5f else it }
                    volumeStart = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == null) {
                        val dx = abs(event.x - downX)
                        val dy = abs(event.y - downY)
                        if (dy > touchSlop && dy > dx) {
                            mode = if (downX < overlay.width / 2f) Mode.BRIGHTNESS else Mode.VOLUME
                        }
                    }
                    when (mode) {
                        Mode.BRIGHTNESS -> {
                            val progress = (downY - event.y) / overlay.height.coerceAtLeast(1)
                            val target = (brightnessStart + progress).coerceIn(0.01f, 1f)
                            activity.window.attributes = activity.window.attributes
                                .apply { screenBrightness = target }
                            show("☀ ${(target * 100).toInt()}%")
                        }
                        Mode.VOLUME -> {
                            val progress = (downY - event.y) / overlay.height.coerceAtLeast(1)
                            val target = (volumeStart + (progress * maxVolume).toInt())
                                .coerceIn(0, maxVolume)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                            show("🔊 ${target * 100 / maxVolume}%")
                        }
                        null -> Unit
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val dx = abs(event.x - downX)
                    val dy = abs(event.y - downY)
                    if (mode == null && dx <= touchSlop && dy <= touchSlop) {
                        val now = System.currentTimeMillis()
                        val isDoubleTap = now - lastTapTime < 300L &&
                            abs(event.x - lastTapX) < overlay.width / 4f
                        if (isDoubleTap) {
                            handler.removeCallbacksAndMessages(null)
                            lastTapTime = 0L
                            val forward = event.x > overlay.width / 2f
                            seekBy(if (forward) 10_000L else -10_000L)
                            show(if (forward) "⏩ 10 detik" else "⏪ 10 detik")
                        } else {
                            lastTapTime = now
                            lastTapX = event.x
                            handler.postDelayed({ onToggleController() }, 300L)
                        }
                    }
                    mode = null
                }
                MotionEvent.ACTION_CANCEL -> mode = null
            }
            true
        }
    }

    private fun show(text: String) {
        indicator.text = text
        indicator.visibility = View.VISIBLE
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ indicator.visibility = View.GONE }, 700L)
    }

    fun detach() {
        handler.removeCallbacksAndMessages(null)
    }
}
