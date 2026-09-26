package com.example.nexushawk

internal object RetentionPolicy {
    fun shouldDelete(usedBytes: Long, freeBytes: Long, maxBytes: Long, minFreeBytes: Long): Boolean =
        usedBytes > maxBytes || freeBytes < minFreeBytes
}
