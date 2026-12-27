package com.shipcounter.app

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.hypot

/**
 * Bo theo doi da doi tuong (Multi-Object Tracker) chuyen cho dem tau de khong bi nham/dem trung:
 * - Gan ID co dinh (#1, #2, ...) cho tung chiec tau.
 * - Chi xac nhan tau sau it nhat `minHits` khung hinh lien tiep (loc nhieu song nuoc / bong nang).
 * - Giu bo nho `maxMissedFrames` khung hinh khi tau tam khuat sau cot/song.
 * - Vung dem (hysteresis) quanh vach ao de tau dập dềnh ngay tren vach khong bi dem 2 lan.
 */
class ShipTracker(
    private val minHits: Int = DEFAULT_MIN_HITS,
    private val maxMissedFrames: Int = 20,
    private val maxCenterDistance: Float = 0.16f,
    private val minIouMatch: Float = 0.15f
) {
    private val tracks = mutableListOf<TrackedShip>()
    private var nextId = 1

    var totalUniqueCount: Int = 0
        private set
    var inCount: Int = 0
        private set
    var outCount: Int = 0
        private set

    fun reset() {
        tracks.clear()
        nextId = 1
        totalUniqueCount = 0
        inCount = 0
        outCount = 0
    }

    fun update(
        detections: List<Detection>,
        lineHorizontal: Boolean,
        linePos: Float,
        nowMs: Long = System.currentTimeMillis()
    ): TrackingSnapshot {
        val newEvents = mutableListOf<CountLogEvent>()

        // 1. Tao danh sach cap ghep (trackIdx, detIdx, score)
        data class Candidate(val tIdx: Int, val dIdx: Int, val matchScore: Float)
        val candidates = mutableListOf<Candidate>()

        for (tIdx in tracks.indices) {
            val tr = tracks[tIdx]
            val tcx = tr.centerX()
            val tcy = tr.centerY()
            for (dIdx in detections.indices) {
                val det = detections[dIdx]
                val iou = ShipDetector.computeIoU(tr.box, det.box)
                val dist = hypot((tcx - det.box.centerX()).toDouble(), (tcy - det.box.centerY()).toDouble()).toFloat()

                if (iou >= minIouMatch || dist <= maxCenterDistance) {
                    val distScore = (1f - (dist / maxCenterDistance)).coerceIn(0f, 1f)
                    val combined = 0.65f * iou + 0.35f * distScore
                    candidates.add(Candidate(tIdx, dIdx, combined))
                }
            }
        }

        // Sap xep diem ghep giam dan, gan 1-1
        candidates.sortByDescending { it.matchScore }
        val matchedTracks = BooleanArray(tracks.size)
        val matchedDets = BooleanArray(detections.size)

        for (c in candidates) {
            if (matchedTracks[c.tIdx] || matchedDets[c.dIdx]) continue
            matchedTracks[c.tIdx] = true
            matchedDets[c.dIdx] = true

            val tr = tracks[c.tIdx]
            val det = detections[c.dIdx]
            // Lam muot toa do box bang EMA de giam rung lac
            tr.box = RectF(
                lerp(tr.box.left, det.box.left, SMOOTH_ALPHA),
                lerp(tr.box.top, det.box.top, SMOOTH_ALPHA),
                lerp(tr.box.right, det.box.right, SMOOTH_ALPHA),
                lerp(tr.box.bottom, det.box.bottom, SMOOTH_ALPHA)
            )
            tr.score = det.score
            tr.label = det.label
            tr.hits += 1
            tr.missedFrames = 0
            addTrailPoint(tr, tr.centerX(), tr.centerY())
        }

        // 2. Tang missedFrames cho cac track chua khop
        for (tIdx in tracks.indices) {
            if (!matchedTracks[tIdx]) {
                tracks[tIdx].missedFrames += 1
            }
        }

        // 3. Tao track moi cho cac detection chua khop
        for (dIdx in detections.indices) {
            if (!matchedDets[dIdx]) {
                val det = detections[dIdx]
                val side = getSide(det.box.centerX(), det.box.centerY(), lineHorizontal, linePos)
                val newTrack = TrackedShip(
                    id = nextId++,
                    box = RectF(det.box),
                    score = det.score,
                    label = det.label,
                    hits = 1,
                    missedFrames = 0,
                    lastSide = side
                )
                addTrailPoint(newTrack, newTrack.centerX(), newTrack.centerY())
                tracks.add(newTrack)
            }
        }

        // 4. Xoa track bi mat dau qua lau
        tracks.removeAll { it.missedFrames > maxMissedFrames }

        // 5. Kiem tra xac nhan va qua vach dem
        val confirmed = mutableListOf<TrackedShip>()
        for (tr in tracks) {
            if (tr.hits < minHits) continue

            // Ghi nhan so luong tau duy nhat
            if (!tr.countedUnique) {
                tr.countedUnique = true
                totalUniqueCount += 1
                newEvents.add(
                    CountLogEvent(nowMs, "DUY_NHAT", tr.id, tr.label, tr.score)
                )
            }

            // Kiem tra cat vach ao (co vung dem chong rung)
            val currentSide = getSide(tr.centerX(), tr.centerY(), lineHorizontal, linePos)
            if (currentSide != 0) {
                if (tr.lastSide != 0 && tr.lastSide != currentSide) {
                    if (tr.lastSide > 0 && currentSide < 0 && !tr.countedIn) {
                        // Tu duoi len tren (hoac phai sang trai) => VAO
                        tr.countedIn = true
                        inCount += 1
                        newEvents.add(
                            CountLogEvent(nowMs, "VAO", tr.id, tr.label, tr.score)
                        )
                    } else if (tr.lastSide < 0 && currentSide > 0 && !tr.countedOut) {
                        // Tu tren xuong duoi (hoac trai sang phai) => RA
                        tr.countedOut = true
                        outCount += 1
                        newEvents.add(
                            CountLogEvent(nowMs, "RA", tr.id, tr.label, tr.score)
                        )
                    }
                }
                tr.lastSide = currentSide
            }

            if (tr.missedFrames <= 4) {
                confirmed.add(tr)
            }
        }

        return TrackingSnapshot(
            confirmedTracks = confirmed,
            activeCount = confirmed.size,
            totalUniqueCount = totalUniqueCount,
            inCount = inCount,
            outCount = outCount,
            newEvents = newEvents
        )
    }

    private fun getSide(cx: Float, cy: Float, horizontal: Boolean, linePos: Float): Int {
        val coord = if (horizontal) cy else cx
        return when {
            coord < linePos - LINE_HYSTERESIS -> -1
            coord > linePos + LINE_HYSTERESIS -> 1
            else -> 0
        }
    }

    private fun addTrailPoint(track: TrackedShip, x: Float, y: Float) {
        track.trail.addLast(PointF(x, y))
        while (track.trail.size > MAX_TRAIL_POINTS) {
            track.trail.removeFirst()
        }
    }

    private fun lerp(a: Float, b: Float, alpha: Float): Float = a + (b - a) * alpha

    companion object {
        const val DEFAULT_MIN_HITS = 3
        private const val SMOOTH_ALPHA = 0.55f
        private const val LINE_HYSTERESIS = 0.025f
        private const val MAX_TRAIL_POINTS = 14
    }
}
