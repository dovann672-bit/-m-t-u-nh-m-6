package com.shipcounter.app

import android.graphics.PointF
import android.graphics.RectF

/**
 * Mot ket qua nhan dien tau tu mo hinh AI (toa do chuan hoa 0f..1f theo khung hinh dau vao).
 */
data class Detection(
    val box: RectF,
    val score: Float,
    val classId: Int,
    val label: String
)

/**
 * Mot doi tuong tau dang duoc theo doi xuyen suot nhieu khung hinh voi ma ID duy nhat.
 */
data class TrackedShip(
    val id: Int,
    var box: RectF,
    var score: Float,
    var label: String,
    var hits: Int = 1,
    var missedFrames: Int = 0,
    var countedUnique: Boolean = false,
    var countedIn: Boolean = false,
    var countedOut: Boolean = false,
    var lastSide: Int = 0, // -1: phia tren/trai, 0: vung dem tren vach, +1: phia duoi/phai
    val trail: ArrayDeque<PointF> = ArrayDeque()
) {
    fun centerX(): Float = box.centerX()
    fun centerY(): Float = box.centerY()
    val isConfirmed: Boolean get() = hits >= ShipTracker.DEFAULT_MIN_HITS
}

/**
 * Mot dau cham thu cong do nguoi dung tu danh dau tren man hinh de chong nham khi tau bi che khuat.
 */
data class ManualPin(
    val id: Int,
    val normX: Float,
    val normY: Float
)

/**
 * Mot ban ghi dem tau de xuat CSV.
 */
data class CountLogEvent(
    val timestampMs: Long,
    val eventType: String, // "VAO", "RA", "DUY_NHAT", "ANH", "THU_CONG"
    val shipId: Int,
    val label: String,
    val confidence: Float
)

enum class CountMode {
    LINE_CROSSING,
    CURRENT_FRAME
}

data class TrackingSnapshot(
    val confirmedTracks: List<TrackedShip>,
    val activeCount: Int,
    val totalUniqueCount: Int,
    val inCount: Int,
    val outCount: Int,
    val newEvents: List<CountLogEvent>
)
