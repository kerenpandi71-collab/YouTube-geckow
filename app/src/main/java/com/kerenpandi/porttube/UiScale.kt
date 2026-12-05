package com.kerenpandi.porttube

import android.content.Context
import android.content.res.Configuration

/**
 * Scales the whole UI by overriding density DPI, so every dp/sp size in layouts
 * shrinks or grows together (70%-125%).
 */
object UiScale {
    val OPTIONS = intArrayOf(70, 80, 90, 100, 110, 125)

    fun apply(base: Context): Context {
        val percent = base.getSharedPreferences("porttube_ui", Context.MODE_PRIVATE)
            .getInt("ui_scale", 100)
        if (percent == 100) return base
        val config = Configuration(base.resources.configuration)
        val scaled = (config.densityDpi.toLong() * percent / 100L).toInt()
        config.densityDpi = scaled.coerceIn(120, 800)
        return base.createConfigurationContext(config)
    }
}
