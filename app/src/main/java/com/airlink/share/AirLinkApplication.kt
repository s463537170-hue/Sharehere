package com.airlink.share

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class AirLinkApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "airlink_transfers",
                "AIRLINK Transfers",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Shows progress and incoming consent requests for AIRLINK"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }
}
