package com.example.nexushawk

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

class NexusHawkApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (getSharedPreferences(NexusHawkService.PREFERENCES, Context.MODE_PRIVATE)
                    .getBoolean(NexusHawkService.KEY_MONITORING_ENABLED, false)) {
                scheduleServiceRestart(this, 3_000)
                Log.e("NexusHawk", "Uncaught exception; monitoring restart scheduled", error)
            }
            previous?.uncaughtException(thread, error)
        }
    }
}

fun scheduleServiceRestart(context: Context, delayMs: Long) {
    val pending = PendingIntent.getService(
        context, 3, Intent(context, NexusHawkService::class.java),
        PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).setExact(
        AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pending
    )
}
