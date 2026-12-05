package com.kerenpandi.porttube

import android.app.Application
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class PortTubeApp : Application() {

    override fun onCreate() {
        super.onCreate()
        try {
            NewPipe.init(DownloaderImpl(), Localization("id", "ID"), ContentCountry("ID"))
        } catch (e: Exception) {
            AppErrorLog.record(this, "Inisialisasi NewPipe", e.message ?: e.toString(), e)
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val wm = WorkManager.getInstance(this)
        val notifEnabled = getSharedPreferences("porttube_subscription_notifications", MODE_PRIVATE)
            .getBoolean("enabled", true)
        if (notifEnabled) {
            // Interval minimum WorkManager = 15 menit; pakai UPDATE agar perubahan
            // jadwal diterapkan tanpa membatalkan siklus yang sedang berjalan.
            val request = PeriodicWorkRequestBuilder<SubscriptionNotificationWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                "porttube_subscription_notifications",
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
            // Cek langsung setiap aplikasi dibuka supaya notif tidak menunggu siklus berikutnya.
            wm.enqueueUniqueWork(
                "porttube_check_now",
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SubscriptionNotificationWorker>()
                    .setConstraints(constraints)
                    .build()
            )
            val trendingEnabled = getSharedPreferences("porttube_subscription_notifications", MODE_PRIVATE)
                .getBoolean("trending_enabled", true)
            if (trendingEnabled) {
                wm.enqueueUniquePeriodicWork(
                    "porttube_trending_notifications",
                    ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<SubscriptionNotificationWorker>(15, TimeUnit.MINUTES)
                        .setConstraints(constraints)
                        .setInputData(
                            androidx.work.Data.Builder()
                                .putString(SubscriptionNotificationWorker.MODE, SubscriptionNotificationWorker.MODE_TRENDING)
                                .build()
                        )
                        .build()
                )
            } else {
                wm.cancelUniqueWork("porttube_trending_notifications")
            }
        } else {
            wm.cancelUniqueWork("porttube_subscription_notifications")
            wm.cancelUniqueWork("porttube_check_now")
            wm.cancelUniqueWork("porttube_trending_notifications")
        }
        // Mesin unduh yt-dlp (python + ffmpeg bundled) diinisialisasi di latar belakang.
        Thread {
            try {
                com.yausername.youtubedl_android.YoutubeDL.getInstance().init(this)
            } catch (e: Exception) {
                AppErrorLog.record(this, "Inisialisasi yt-dlp", e.message ?: e.toString(), e)
            }
            try {
                // Perbarui biner yt-dlp agar tahan perubahan YouTube (ala LibreTube).
                com.yausername.youtubedl_android.YoutubeDL.getInstance()
                    .updateYoutubeDL(this, com.yausername.youtubedl_android.YoutubeDL.UpdateChannel.STABLE)
            } catch (e: Throwable) {
                AppErrorLog.record(this, "Update yt-dlp", e.message ?: e.toString(), e)
            }
        }.start()

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            AppErrorLog.record(this, "Crash tidak tertangani: " + thread.name, throwable.message ?: throwable.toString(), throwable)
            previousHandler?.uncaughtException(thread, throwable)
        }
    }
}
