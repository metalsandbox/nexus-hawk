package com.example.nexushawk

import java.nio.ByteBuffer
import kotlin.math.abs

data class MotionMask(val left: Float, val top: Float, val right: Float, val bottom: Float)
data class MotionResult(val scorePercent: Double, val motion: Boolean, val changedPixels: Int, val sampledPixels: Int, val region: String, val processingMs: Double)
data class MotionSample(val result: MotionResult, val yPlane: ByteArray)

class MotionDetector(
    pixelDeltaThreshold: Int = 20,
    motionScoreThresholdPercent: Double = 2.5
) {
    @Volatile private var pixelDeltaThreshold = pixelDeltaThreshold
    @Volatile private var motionScoreThresholdPercent = motionScoreThresholdPercent
    private var previous: ByteArray? = null
    private var sourceScratch = ByteArray(0)
    @Volatile private var masks: List<MotionMask> = emptyList()
    @Volatile private var maskMap = BooleanArray(320 * 240)
    private var maskWidth = 320
    private var maskHeight = 240

    fun setMasks(newMasks: List<MotionMask>) {
        masks = newMasks
        rebuildMaskMap(maskWidth, maskHeight)
    }
    fun reset() { previous = null }
    fun setThresholds(pixelDelta: Int, scorePercent: Double) {
        pixelDeltaThreshold = pixelDelta
        motionScoreThresholdPercent = scorePercent
        reset()
    }

    fun process(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): MotionSample {
        val started = System.nanoTime()
        val sampleWidth = minOf(width, 320)
        val sampleHeight = minOf(height, 240)
        if (sampleWidth != maskWidth || sampleHeight != maskHeight) rebuildMaskMap(sampleWidth, sampleHeight)
        val current = ByteArray(sampleWidth * sampleHeight)
        val required = rowStride * height
        if (sourceScratch.size < required) sourceScratch = ByteArray(required)
        val source = buffer.duplicate()
        source.position(0)
        source.get(sourceScratch, 0, minOf(source.remaining(), required))
        var target = 0
        for (y in 0 until sampleHeight) {
            val rowOffset = (y * height / sampleHeight) * rowStride
            for (x in 0 until sampleWidth) current[target++] = sourceScratch[rowOffset + (x * width / sampleWidth) * pixelStride]
        }
        val old = previous
        previous = current
        if (old == null) return MotionSample(MotionResult(0.0, false, 0, 0, "none", elapsedMs(started)), current)

        val activeMaskMap = maskMap
        var changed = 0
        var sampled = 0
        var minX = sampleWidth
        var minY = sampleHeight
        var maxX = -1
        var maxY = -1
        var index = 0
        for (y in 0 until sampleHeight) for (x in 0 until sampleWidth) {
            if (!activeMaskMap[index]) {
                sampled++
                if (abs((current[index].toInt() and 0xff) - (old[index].toInt() and 0xff)) >= pixelDeltaThreshold) {
                    changed++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            index++
        }
        val score = if (sampled == 0) 0.0 else changed * 100.0 / sampled
        return MotionSample(MotionResult(score, score >= motionScoreThresholdPercent, changed, sampled,
            if (changed == 0) "none" else "$minX,$minY-$maxX,$maxY", elapsedMs(started)), current)
    }

    private fun elapsedMs(started: Long) = (System.nanoTime() - started) / 1_000_000.0

    @Synchronized private fun rebuildMaskMap(width: Int, height: Int) {
        maskWidth = width; maskHeight = height
        maskMap = BooleanArray(width * height).also { map -> masks.forEach { mask ->
            val left = (mask.left * width).toInt().coerceIn(0, width); val top = (mask.top * height).toInt().coerceIn(0, height)
            val right = (mask.right * width).toInt().coerceIn(left, width); val bottom = (mask.bottom * height).toInt().coerceIn(top, height)
            for (y in top until bottom) java.util.Arrays.fill(map, y * width + left, y * width + right, true)
        } }
    }
}
