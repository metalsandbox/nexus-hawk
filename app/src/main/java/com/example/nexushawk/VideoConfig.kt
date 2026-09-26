package com.example.nexushawk

import android.content.Context
import android.graphics.SurfaceTexture
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList

data class VideoConfig(val facing: Int, val width: Int, val height: Int, val fps: Int, val encoder: String) {
    val facingName get() = if (facing == CameraCharacteristics.LENS_FACING_FRONT) "front" else "back"
    override fun toString() = "$facingName ${width}x$height@$fps $encoder"
}

class VideoConfigManager(private val context: Context) {
    private val cameras = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val prefs = context.getSharedPreferences(NexusHawkService.PREFERENCES, Context.MODE_PRIVATE)
    private val optionCache = mutableMapOf<Int, List<VideoConfig>>()

    fun load(): VideoConfig = VideoConfig(
        prefs.getInt(KEY_FACING, CameraCharacteristics.LENS_FACING_BACK),
        prefs.getInt(KEY_WIDTH, 640), prefs.getInt(KEY_HEIGHT, 480), prefs.getInt(KEY_FPS, 15),
        prefs.getString(KEY_ENCODER, "OMX.qcom.video.encoder.avc") ?: "OMX.qcom.video.encoder.avc"
    ).let { if (isValid(it)) it else defaultConfig(it.facing) }

    fun save(config: VideoConfig) {
        require(isValid(config)) { "Unsupported video configuration: $config" }
        prefs.edit().putInt(KEY_FACING, config.facing).putInt(KEY_WIDTH, config.width).putInt(KEY_HEIGHT, config.height)
            .putInt(KEY_FPS, config.fps).putString(KEY_ENCODER, config.encoder).apply()
    }

    fun defaultConfig(facing: Int = CameraCharacteristics.LENS_FACING_BACK): VideoConfig {
        val preferred = VideoConfig(facing, 640, 480, 15, "OMX.qcom.video.encoder.avc")
        if (isValid(preferred)) return preferred
        return options(facing).firstOrNull() ?: error("No compatible AVC configuration for camera")
    }

    @Synchronized
    fun options(facing: Int): List<VideoConfig> = optionCache.getOrPut(facing) { discoverOptions(facing) }

    private fun discoverOptions(facing: Int): List<VideoConfig> {
        val id = cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == facing } ?: return emptyList()
        val chars = cameras.getCameraCharacteristics(id)
        val map = chars[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
        val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty().map { it.width to it.height }.toSet()
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            .filter { (it.width to it.height) in yuvSizes && it.width >= 320 && it.height >= 240 && it.width <= 1920 && it.height <= 1080 }
            .distinctBy { it.width to it.height }.sortedBy { it.width * it.height }
        val fpsValues = chars[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()
            .filter { it.lower == it.upper }.map { it.lower }.filter { it in 5..30 }.distinct().sorted()
        val result = mutableListOf<VideoConfig>()
        encoders().forEach { encoder ->
            val caps = encoder.getCapabilitiesForType("video/avc").videoCapabilities ?: return@forEach
            sizes.forEach { size -> fpsValues.forEach { fps ->
                if (runCatching { caps.areSizeAndRateSupported(size.width, size.height, fps.toDouble()) }.getOrDefault(false))
                    result += VideoConfig(facing, size.width, size.height, fps, encoder.name)
            } }
        }
        return result
    }

    fun isValid(config: VideoConfig) = options(config.facing).contains(config)

    fun json(active: VideoConfig): String {
        fun escape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
        val rows = listOf(CameraCharacteristics.LENS_FACING_BACK, CameraCharacteristics.LENS_FACING_FRONT).flatMap(::options)
        return rows.joinToString(prefix = "{\"active\":{\"camera\":\"${active.facingName}\",\"width\":${active.width},\"height\":${active.height},\"fps\":${active.fps},\"encoder\":\"${escape(active.encoder)}\"},\"options\":[", postfix = "]}") {
            "{\"camera\":\"${it.facingName}\",\"width\":${it.width},\"height\":${it.height},\"fps\":${it.fps},\"encoder\":\"${escape(it.encoder)}\"}"
        }
    }

    private fun encoders(): List<MediaCodecInfo> = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { it.isEncoder && it.supportedTypes.any { type -> type.equals("video/avc", true) } }

    companion object {
        const val KEY_FACING = "camera_facing"
        const val KEY_WIDTH = "video_width"
        const val KEY_HEIGHT = "video_height"
        const val KEY_FPS = "video_fps"
        const val KEY_ENCODER = "video_encoder"
    }
}
