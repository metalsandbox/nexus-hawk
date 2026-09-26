package com.example.nexushawk

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class MotionMaskStore(context: Context) {
    private val preferences = context.getSharedPreferences("motion_masks", Context.MODE_PRIVATE)

    fun load(facing: Int): List<MotionMask> = try {
        val array = JSONArray(preferences.getString(key(facing), preferences.getString(LEGACY_KEY, "[]")))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            sanitize(MotionMask(
                item.optDouble("left").toFloat(), item.optDouble("top").toFloat(),
                item.optDouble("right").toFloat(), item.optDouble("bottom").toFloat()
            ))
        }
    } catch (_: Throwable) { emptyList() }

    fun saveJson(facing: Int, body: String): List<MotionMask> {
        val array = JSONArray(body)
        require(array.length() <= 16) { "At most 16 masks are allowed" }
        val masks = (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            sanitize(MotionMask(
                item.getDouble("left").toFloat(), item.getDouble("top").toFloat(),
                item.getDouble("right").toFloat(), item.getDouble("bottom").toFloat()
            )) ?: throw IllegalArgumentException("Invalid mask at index $index")
        }
        preferences.edit().putString(key(facing), toJson(masks)).commit()
        return masks
    }

    fun toJson(masks: List<MotionMask>): String = JSONArray().apply {
        masks.forEach { mask -> put(JSONObject().apply {
            put("left", mask.left); put("top", mask.top); put("right", mask.right); put("bottom", mask.bottom)
        }) }
    }.toString()

    private fun sanitize(mask: MotionMask): MotionMask? {
        if (!mask.left.isFinite() || !mask.top.isFinite() || !mask.right.isFinite() || !mask.bottom.isFinite()) return null
        if (mask.left < 0f || mask.top < 0f || mask.right > 1f || mask.bottom > 1f) return null
        if (mask.right - mask.left < 0.01f || mask.bottom - mask.top < 0.01f) return null
        return mask
    }

    private fun key(facing: Int) = if (facing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT) "rectangles_front" else "rectangles_back"

    companion object { private const val LEGACY_KEY = "rectangles" }
}
