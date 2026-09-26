package com.example.nexushawk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val enabled = context.getSharedPreferences(NexusHawkService.PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(NexusHawkService.KEY_MONITORING_ENABLED, false)
        if (!enabled) {
            Log.i(TAG, "Boot completed; monitoring was disabled")
            return
        }
        val service = Intent(context, NexusHawkService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(service) else context.startService(service)
        Log.i(TAG, "Boot completed; monitoring service requested")
    }

    companion object { private const val TAG = "NexusHawk" }
}
