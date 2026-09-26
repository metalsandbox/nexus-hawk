package com.example.nexushawk

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceCapabilityProbe(private val context: Context) {
    fun collect(): String = buildString {
        line("Nexus Hawk device capability report")
        line("generated_utc=${SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date())}")
        line("manufacturer=${Build.MANUFACTURER}")
        line("model=${Build.MODEL}")
        line("device=${Build.DEVICE}")
        line("hardware=${Build.HARDWARE}")
        line("android_release=${Build.VERSION.RELEASE}")
        line("sdk=${Build.VERSION.SDK_INT}")
        line("fingerprint=${Build.FINGERPRINT}")
        line()
        appendCameraCapabilities()
        appendCodecCapabilities()
        appendThermalCapabilities()
        appendBatteryCapabilities()
        appendStorageCapabilities()
        appendMemoryCapabilities()
    }

    private fun StringBuilder.appendCameraCapabilities() {
        line("[camera2]")
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        line("camera_count=${manager.cameraIdList.size}")
        manager.cameraIdList.forEach { id ->
            try {
                val c = manager.getCameraCharacteristics(id)
                line("camera.$id.facing=${facingName(c[CameraCharacteristics.LENS_FACING])}")
                line("camera.$id.hardware_level=${hardwareLevelName(c[CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL])}")
                line("camera.$id.sensor_orientation=${c[CameraCharacteristics.SENSOR_ORIENTATION]}")
                line("camera.$id.capabilities=${c[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.joinToString() ?: "unavailable"}")
                line("camera.$id.fps_ranges=${c[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.joinToString() ?: "unavailable"}")
                val map = c[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
                if (map == null) {
                    line("camera.$id.stream_map=unavailable")
                } else {
                    line("camera.$id.yuv_420_888_sizes=${formatSizes(map.getOutputSizes(ImageFormat.YUV_420_888))}")
                    line("camera.$id.surface_texture_sizes=${formatSizes(map.getOutputSizes(SurfaceTexture::class.java))}")
                    line("camera.$id.output_formats=${map.outputFormats.joinToString()}")
                }
            } catch (error: Throwable) {
                line("camera.$id.error=${error.javaClass.simpleName}: ${error.message}")
            }
        }
        line()
    }

    private fun StringBuilder.appendCodecCapabilities() {
        line("[media_codec_avc_encoders]")
        val codecs = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.any { type -> type.equals("video/avc", true) } }
        line("encoder_count=${codecs.size}")
        codecs.forEachIndexed { index, info ->
            val prefix = "encoder.$index"
            line("$prefix.name=${info.name}")
            line("$prefix.hardware_accelerated=${if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else "unknown_api25"}")
            try {
                val caps = info.getCapabilitiesForType("video/avc")
                line("$prefix.color_formats=${caps.colorFormats.joinToString()}")
                line("$prefix.surface_input=${caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)}")
                line("$prefix.profile_levels=${caps.profileLevels.joinToString { "${it.profile}:${it.level}" }}")
                val video = caps.videoCapabilities
                if (video == null) {
                    line("$prefix.video_capabilities=unavailable")
                } else {
                    line("$prefix.widths=${video.supportedWidths}")
                    line("$prefix.heights=${video.supportedHeights}")
                    line("$prefix.frame_rates=${video.supportedFrameRates}")
                    line("$prefix.bitrates=${video.bitrateRange}")
                    line("$prefix.supports_640x480_15=${video.areSizeAndRateSupported(640, 480, 15.0)}")
                    line("$prefix.supports_640x480=${video.isSizeSupported(640, 480)}")
                }
            } catch (error: Throwable) {
                line("$prefix.error=${error.javaClass.simpleName}: ${error.message}")
            }
        }
        line()
    }

    private fun StringBuilder.appendThermalCapabilities() {
        line("[thermal]")
        val root = File("/sys/class/thermal")
        val zones = root.listFiles { file -> file.name.startsWith("thermal_zone") }
            ?.sortedBy { it.name }
            .orEmpty()
        line("zone_count=${zones.size}")
        zones.forEach { zone ->
            line("${zone.name}.type=${readSysFile(File(zone, "type"))}")
            line("${zone.name}.temp=${readSysFile(File(zone, "temp"))}")
        }
        line()
    }

    private fun StringBuilder.appendBatteryCapabilities() {
        line("[battery]")
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (battery == null) {
            line("status=unavailable")
        } else {
            val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val percent = if (level >= 0 && scale > 0) level * 100.0 / scale else -1.0
            line("level_percent=${String.format(Locale.US, "%.1f", percent)}")
            line("temperature_tenths_c=${battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)}")
            line("voltage_mv=${battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)}")
            line("status=${battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)}")
            line("plugged=${battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)}")
            line("health=${battery.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)}")
        }
        line()
    }

    private fun StringBuilder.appendStorageCapabilities() {
        line("[storage]")
        val data = StatFs(Environment.getDataDirectory().absolutePath)
        line("data_total_bytes=${data.totalBytes}")
        line("data_available_bytes=${data.availableBytes}")
        line("app_files_dir=${context.filesDir.absolutePath}")
        line("app_external_files_dir=${context.getExternalFilesDir(null)?.absolutePath ?: "unavailable"}")
        line()
    }

    private fun StringBuilder.appendMemoryCapabilities() {
        line("[memory]")
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        line("total_bytes=${info.totalMem}")
        line("available_bytes=${info.availMem}")
        line("low_memory=${info.lowMemory}")
        line("app_memory_class_mb=${manager.memoryClass}")
    }

    private fun readSysFile(file: File): String = try {
        file.readText().trim().ifEmpty { "empty" }
    } catch (error: Throwable) {
        "unreadable(${error.javaClass.simpleName})"
    }

    private fun formatSizes(sizes: Array<android.util.Size>?): String =
        sizes?.sortedBy { it.width * it.height }?.joinToString { "${it.width}x${it.height}" } ?: "unavailable"

    private fun facingName(value: Int?): String = when (value) {
        CameraCharacteristics.LENS_FACING_BACK -> "BACK"
        CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
        CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN($value)"
    }

    private fun hardwareLevelName(value: Int?): String = when (value) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        else -> "UNKNOWN($value)"
    }

    private fun StringBuilder.line(value: Any? = "") {
        append(value).append('\n')
    }
}
