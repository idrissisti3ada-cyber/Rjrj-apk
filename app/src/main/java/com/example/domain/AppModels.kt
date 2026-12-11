package com.example.domain

import android.graphics.Rect

data class BrowserProfile(
    val id: String,
    val name: String,
    val slotIndex: Int, // 0..7 isolated WebView process slot
    val defaultUrl: String = "https://shop2game.com"
)

data class NormalizedRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val watcherKind: RegionWatcherKind = RegionWatcherKind.BOTH
) {
    fun toPixelRect(screenWidth: Int, screenHeight: Int): Rect {
        val l = (left.coerceIn(0f, 1f) * screenWidth).toInt()
        val t = (top.coerceIn(0f, 1f) * screenHeight).toInt()
        val r = (right.coerceIn(0f, 1f) * screenWidth).toInt()
        val b = (bottom.coerceIn(0f, 1f) * screenHeight).toInt()
        return Rect(
            minOf(l, r),
            minOf(t, b),
            maxOf(l, r).coerceAtLeast(minOf(l, r) + 1),
            maxOf(t, b).coerceAtLeast(minOf(t, b) + 1)
        )
    }

    fun isValid(): Boolean = (right - left) >= 0.03f && (bottom - top) >= 0.02f
}

enum class RegionWatcherKind(val id: String, val label: String) {
    BOTH("both", "OCR & Text Copier"),
    OCR_ONLY("ocr", "OCR Watcher"),
    TEXT_ONLY("text", "Text Copier");

    companion object {
        fun fromId(id: String?): RegionWatcherKind =
            entries.firstOrNull { it.id == id } ?: BOTH
    }
}

data class ScreenCoord(
    val x: Float,
    val y: Float
)

data class TeamCodeConfig(
    val enabled: Boolean = false,
    val waitingActive: Boolean = false,
    val continuousOcrActive: Boolean = false,
    val coord1: ScreenCoord? = null,
    val coord2: ScreenCoord? = null,
    val nextCoordSlotToPick: Int = 1, // Alternates 1 -> 2 -> 1 on double taps
    val tapDelayMs: Long = 120L,
    val watchRegion: NormalizedRegion? = null
)
