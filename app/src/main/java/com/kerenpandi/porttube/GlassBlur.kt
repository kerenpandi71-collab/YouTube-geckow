package com.kerenpandi.porttube

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.appcompat.app.AlertDialog

object GlassBlur {

    private const val DIALOG_BLUR_RADIUS = 56

    // Tampilkan dialog dengan latar kaca + blur asli di belakangnya (Android 12+).
    fun show(builder: AlertDialog.Builder): AlertDialog {
        val dialog = builder.create()
        dialog.show()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            dialog.window?.let { window ->
                try {
                    if (window.decorView != null) {
                        window.setBackgroundDrawableResource(R.drawable.bg_dialog_glass)
                        window.setBackgroundBlurRadius(DIALOG_BLUR_RADIUS)
                    }
                } catch (e: Exception) {
                    // Blur hanya efek visual; abaikan bila window sedang tidak siap.
                }
            }
        }
        return dialog
    }

    // Blur konten di belakang sebuah view (mis. daftar feed saat saran pencarian tampil).
    fun blurView(view: View?, radius: Float = 24f) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || view == null) return
        view.setRenderEffect(
            RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
        )
    }

    fun clearView(view: View?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || view == null) return
        view.setRenderEffect(null)
    }
}
