package com.example.nexushawk

import android.content.Context

data class MotionSettings(val pixelDelta: Int, val scorePercent: Double, val verifyMs: Long, val quietMs: Long)

class MotionSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("motion_settings", Context.MODE_PRIVATE)

    fun load() = MotionSettings(
        prefs.getInt("pixel_delta", 20),
        java.lang.Double.longBitsToDouble(prefs.getLong("score_bits", java.lang.Double.doubleToRawLongBits(2.5))),
        prefs.getLong("verify_ms", 750), prefs.getLong("quiet_ms", 10_000)
    ).validated()

    fun save(settings: MotionSettings): MotionSettings {
        val value = settings.validated()
        prefs.edit().putInt("pixel_delta", value.pixelDelta)
            .putLong("score_bits", java.lang.Double.doubleToRawLongBits(value.scorePercent))
            .putLong("verify_ms", value.verifyMs).putLong("quiet_ms", value.quietMs).commit()
        return value
    }

    fun json(value: MotionSettings = load()) = """{"pixelDelta":${value.pixelDelta},"scorePercent":${value.scorePercent},"verifyMs":${value.verifyMs},"quietMs":${value.quietMs}}"""

    private fun MotionSettings.validated(): MotionSettings {
        require(pixelDelta in 1..255) { "pixelDelta must be 1..255" }
        require(scorePercent in 0.01..100.0) { "scorePercent must be 0.01..100" }
        require(verifyMs in 0..60_000) { "verifyMs must be 0..60000" }
        require(quietMs in 500..300_000) { "quietMs must be 500..300000" }
        return this
    }
}
