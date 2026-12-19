package com.jarvis.assistant.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager

/** Dados do card de saudação ("status do sistema"). */
data class SystemStatus(
    val batteryPercent: Int,
    val charging: Boolean,
    val network: String,
    val freeRamPercent: Int,
)

object SystemStatusReader {

    fun read(context: Context): SystemStatus {
        val app = context.applicationContext
        return SystemStatus(
            batteryPercent = batteryPercent(app),
            charging = isCharging(app),
            network = networkName(app),
            freeRamPercent = freeRamPercent(app),
        )
    }

    private fun batteryIntent(context: Context): Intent? =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    private fun batteryPercent(context: Context): Int {
        val intent = batteryIntent(context) ?: return 0
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return 0
        return (level * 100 / scale).coerceIn(0, 100)
    }

    private fun isCharging(context: Context): Boolean {
        val status = batteryIntent(context)?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: return false
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun networkName(context: Context): String {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return "Offline"
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Dados móveis"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Online"
        }
    }

    private fun freeRamPercent(context: Context): Int {
        val am = context.getSystemService(ActivityManager::class.java) ?: return 0
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        if (info.totalMem <= 0L) return 0
        return (info.availMem * 100 / info.totalMem).toInt().coerceIn(0, 100)
    }
}
