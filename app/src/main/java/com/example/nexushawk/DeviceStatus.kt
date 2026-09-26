package com.example.nexushawk

import android.content.Context
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.StatFs
import android.os.SystemClock
import android.content.Intent
import android.content.IntentFilter
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

object DeviceStatus {
    private var previousCpuTotal = 0L
    private var previousCpuIdle = 0L
    fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList().asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Throwable) { null }

    fun json(context: Context, pipeline: String): String {
        val memory = parseMemInfo()
        val stat = StatFs(context.filesDir.absolutePath)
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batteryTemperature = (batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1) / 10.0
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        return """{"pipeline":"${escape(pipeline)}","ip":${localIpv4()?.let { "\"$it\"" } ?: "null"},"uptimeSeconds":${SystemClock.elapsedRealtime() / 1000},"cpuPercent":${"%.1f".format(Locale.US, cpuPercent())},"memoryTotalKb":${memory.first},"memoryAvailableKb":${memory.second},"storageTotalBytes":${stat.totalBytes},"storageFreeBytes":${stat.availableBytes},"batteryPercent":${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)},"batteryTemperatureC":${"%.1f".format(Locale.US, batteryTemperature)},"wifiRssi":${wifi.connectionInfo?.rssi ?: -127},"thermal":${thermalJson()}}"""
    }

    @Synchronized private fun cpuPercent(): Double = try {
        val values = File("/proc/stat").bufferedReader().use { it.readLine() }.split(Regex("\\s+")).drop(1).mapNotNull(String::toLongOrNull)
        val total = values.sum(); val idle = (values.getOrNull(3) ?: 0) + (values.getOrNull(4) ?: 0)
        val totalDelta = total - previousCpuTotal; val idleDelta = idle - previousCpuIdle
        previousCpuTotal = total; previousCpuIdle = idle
        if (totalDelta <= 0) 0.0 else (totalDelta - idleDelta) * 100.0 / totalDelta
    } catch (_: Throwable) { 0.0 }

    private fun parseMemInfo(): Pair<Long, Long> {
        val values = File("/proc/meminfo").readLines().associate { line ->
            val parts = line.split(Regex("\\s+")); parts[0].removeSuffix(":") to (parts.getOrNull(1)?.toLongOrNull() ?: 0)
        }
        return (values["MemTotal"] ?: 0) to (values["MemAvailable"] ?: values["MemFree"] ?: 0)
    }

    private fun thermalJson(): String {
        val zones = File("/sys/class/thermal").listFiles { file -> file.name.startsWith("thermal_zone") } ?: emptyArray()
        return zones.mapNotNull { zone ->
            try {
                val type = File(zone, "type").readText().trim()
                val raw = File(zone, "temp").readText().trim().toDouble()
                val celsius = if (raw > 1000) raw / 1000 else raw
                "{\"type\":\"${escape(type)}\",\"celsius\":${"%.1f".format(Locale.US, celsius)}}"
            } catch (_: Throwable) { null }
        }.joinToString(prefix = "[", postfix = "]")
    }

    private fun escape(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")
}
