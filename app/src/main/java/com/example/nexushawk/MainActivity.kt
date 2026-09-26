package com.example.nexushawk

import android.app.Activity
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var addressView: TextView
    private lateinit var portInput: EditText

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == NexusHawkService.ACTION_STATUS_CHANGED) {
                renderServiceStatus(intent.getBooleanExtra(NexusHawkService.EXTRA_RUNNING, false))
                renderDashboardAddress()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Log.i(TAG, "Nexus Hawk started")
        startButton = findViewById(R.id.start_service)
        stopButton = findViewById(R.id.stop_service)
        addressView = findViewById(R.id.dashboard_address)
        portInput = findViewById(R.id.dashboard_port)
        portInput.setText(dashboardPort().toString())
        startButton.setOnClickListener { startMonitoringService() }
        stopButton.setOnClickListener { startService(Intent(this, NexusHawkService::class.java).setAction(NexusHawkService.ACTION_STOP)) }
        findViewById<Button>(R.id.save_dashboard_port).setOnClickListener { saveDashboardPort() }
        renderDashboardAddress()
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(statusReceiver, IntentFilter(NexusHawkService.ACTION_STATUS_CHANGED))
    }

    override fun onResume() {
        super.onResume()
        renderServiceStatus(isServiceRunning())
        renderDashboardAddress()
    }

    override fun onStop() {
        unregisterReceiver(statusReceiver)
        super.onStop()
    }

    private fun saveDashboardPort() {
        val port = portInput.text.toString().toIntOrNull()
        if (port == null || port !in 1..65_535) {
            Toast.makeText(this, R.string.dashboard_port_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        preferences().edit().putInt(NexusHawkService.KEY_DASHBOARD_PORT, port).apply()
        renderDashboardAddress()
        if (isServiceRunning()) startService(Intent(this, NexusHawkService::class.java)
            .setAction(NexusHawkService.ACTION_APPLY_DASHBOARD_PORT)
            .putExtra(NexusHawkService.EXTRA_DASHBOARD_PORT, port))
        portInput.clearFocus()
    }

    private fun renderDashboardAddress() { addressView.text = DeviceStatus.localIpv4() ?: getString(R.string.webui_unavailable) }
    private fun dashboardPort() = preferences().getInt(NexusHawkService.KEY_DASHBOARD_PORT, NexusHawkService.DEFAULT_DASHBOARD_PORT)
    private fun preferences() = getSharedPreferences(NexusHawkService.PREFERENCES, Context.MODE_PRIVATE)

    private fun startMonitoringService() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
            return
        }
        val intent = Intent(this, NexusHawkService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startMonitoringService()
    }

    @Suppress("DEPRECATION")
    private fun isServiceRunning(): Boolean {
        val manager = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == NexusHawkService::class.java.name }
    }

    private fun renderServiceStatus(running: Boolean) {
        startButton.isEnabled = !running
        stopButton.isEnabled = running
    }

    companion object {
        private const val TAG = "NexusHawk"
        private const val CAMERA_PERMISSION_REQUEST = 10
    }
}
