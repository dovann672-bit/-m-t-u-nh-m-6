package com.shipcounter.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Lop ve de len khung hinh camera/anh:
 * - Hop bao + mau rieng biet theo ID (#1, #2, ...) + do tin cay (%)
 * - Vet di chuyen (trail) de biet tau dang chay huong nao
 * - Vach dem ao (keo tha duoc bang tay)
 * - Dau cham thu cong (M1, M2, ...) khi nguoi dung cham man hinh de danh dau tau bi khuat
 */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var trackedShips: List<TrackedShip> = emptyList()
    private var staticDetections: List<Detection> = emptyList()
    private var manualPins: List<ManualPin> = emptyList()

    private var isStaticPhoto: Boolean = false
    private var sourceWidth: Int = 1
    private var sourceHeight: Int = 1

    var countMode: CountMode = CountMode.LINE_CROSSING
    var lineHorizontal: Boolean = true
    var linePos: Float = 0.5f // 0.15f..0.85f
    var manualTapEnabled: Boolean = false

    var onLineMoved: ((Float) -> Unit)? = null
    var onManualTap: ((normX: Float, normY: Float) -> Unit)? = null

    private var draggingLine: Boolean = false

    private val idPalette = intArrayOf(
        Color.parseColor("#22D3EE"), // cyan
        Color.parseColor("#22C55E"), // green
        Color.parseColor("#F59E0B"), // amber
        Color.parseColor("#A78BFA"), // purple
        Color.parseColor("#FB7185"), // rose
        Color.parseColor("#38BDF8"), // sky
        Color.parseColor("#4ADE80"), // light green
        Color.parseColor("#FACC15")  // yellow
    )

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        textSize = 32f
        isFakeBoldText = true
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FACC15")
        strokeWidth = 7f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(22f, 14f), 0f)
    }

    private val lineTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FACC15")
        textSize = 34f
        isFakeBoldText = true
        setShadowLayer(4f, 0f, 2f, Color.BLACK)
    }

    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F97316")
        style = Paint.Style.FILL
    }

    private val pinStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val pinTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val pathScratch = Path()

    fun setLiveState(ships: List<TrackedShip>, srcW: Int, srcH: Int) {
        isStaticPhoto = false
        trackedShips = ships
        staticDetections = emptyList()
        sourceWidth = max(1, srcW)
        sourceHeight = max(1, srcH)
        invalidate()
    }

    fun setStaticPhotoState(detections: List<Detection>, srcW: Int, srcH: Int) {
        isStaticPhoto = true
        staticDetections = detections
        trackedShips = emptyList()
        sourceWidth = max(1, srcW)
        sourceHeight = max(1, srcH)
        invalidate()
    }

    fun setManualPins(pins: List<ManualPin>) {
        manualPins = pins
        invalidate()
    }

    /**
     * Anh xa toa do chuan hoa (0..1) sang toa do pixel tren View khop voi:
     * - CameraX PreviewView `fillCenter` (cat vien) khi live camera
     * - ImageView `fitCenter` (vien den) khi xem anh tinh
     */
    private fun mapNormToView(nx: Float, ny: Float): Pair<Float, Float> {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return 0f to 0f

        val sw = sourceWidth.toFloat()
        val sh = sourceHeight.toFloat()
        val scale = if (isStaticPhoto) {
            min(vw / sw, vh / sh)
        } else {
            max(vw / sw, vh / sh)
        }
        val drawnW = sw * scale
        val drawnH = sh * scale
        val offsetX = (vw - drawnW) / 2f
        val offsetY = (vh - drawnH) / 2f
        return (offsetX + nx * drawnW) to (offsetY + ny * drawnH)
    }

    private fun mapViewToNorm(vx: Float, vy: Float): Pair<Float, Float> {
        val vw = width.toFloat().coerceAtLeast(1f)
        val vh = height.toFloat().coerceAtLeast(1f)
        val sw = sourceWidth.toFloat()
        val sh = sourceHeight.toFloat()
        val scale = if (isStaticPhoto) {
            min(vw / sw, vh / sh)
        } else {
            max(vw / sw, vh / sh)
        }
        val drawnW = (sw * scale).coerceAtLeast(1f)
        val drawnH = (sh * scale).coerceAtLeast(1f)
        val offsetX = (vw - drawnW) / 2f
        val offsetY = (vh - drawnH) / 2f
        val nx = ((vx - offsetX) / drawnW).coerceIn(0f, 1f)
        val ny = ((vy - offsetY) / drawnH).coerceIn(0f, 1f)
        return nx to ny
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // 1. Ve vach dem ao khi o che do Qua vach (live camera)
        if (!isStaticPhoto && countMode == CountMode.LINE_CROSSING) {
            drawCountingLine(canvas)
        }

        // 2. Ve cac tau dang theo doi (live) hoac tau phat hien tren anh tinh
        if (isStaticPhoto) {
            for ((idx, det) in staticDetections.withIndex()) {
                val id = idx + 1
                val color = idPalette[id % idPalette.size]
                val pct = (det.score * 100f).toInt()
                drawShipBox(canvas, det.box, "#$id ${det.label} $pct%", color)
            }
        } else {
            for (ship in trackedShips) {
                val color = idPalette[ship.id % idPalette.size]
                // Vet duong di chuyen
                if (ship.trail.size >= 2) {
                    trailPaint.color = color
                    trailPaint.alpha = 180
                    pathScratch.reset()
                    val first = ship.trail.first()
                    val (fx, fy) = mapNormToView(first.x, first.y)
                    pathScratch.moveTo(fx, fy)
                    for (p in ship.trail) {
                        val (px, py) = mapNormToView(p.x, p.y)
                        pathScratch.lineTo(px, py)
                    }
                    canvas.drawPath(pathScratch, trailPaint)
                }
                val pct = (ship.score * 100f).toInt()
                val mark = when {
                    ship.countedIn -> " ✓V"
                    ship.countedOut -> " ✓R"
                    else -> ""
                }
                drawShipBox(canvas, ship.box, "#${ship.id}$mark $pct%", color)
            }
        }

        // 3. Ve cac dau cham thu cong (M1, M2, ...)
        for (pin in manualPins) {
            val (px, py) = mapNormToView(pin.normX, pin.normY)
            canvas.drawCircle(px, py, 24f, pinPaint)
            canvas.drawCircle(px, py, 24f, pinStrokePaint)
            val textY = py - (pinTextPaint.descent() + pinTextPaint.ascent()) / 2f
            canvas.drawText("M${pin.id}", px, textY, pinTextPaint)
        }
    }

    private fun drawCountingLine(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (lineHorizontal) {
            val (_, ly) = mapNormToView(0.5f, linePos)
            canvas.drawLine(0f, ly, w, ly, linePaint)
            canvas.drawText("▲ VÀO", 24f, (ly - 18f).coerceAtLeast(160f), lineTextPaint)
            canvas.drawText("▼ RA", 24f, (ly + 44f).coerceAtMost(h - 220f), lineTextPaint)
        } else {
            val (lx, _) = mapNormToView(linePos, 0.5f)
            canvas.drawLine(lx, 0f, lx, h, linePaint)
            canvas.drawText("◄ VÀO", (lx - 130f).coerceAtLeast(20f), h * 0.45f, lineTextPaint)
            canvas.drawText("RA ►", (lx + 16f).coerceAtMost(w - 110f), h * 0.45f, lineTextPaint)
        }
    }

    private fun drawShipBox(canvas: Canvas, normBox: RectF, title: String, color: Int) {
        val (l, t) = mapNormToView(normBox.left, normBox.top)
        val (r, b) = mapNormToView(normBox.right, normBox.bottom)

        boxPaint.color = color
        canvas.drawRoundRect(l, t, r, b, 10f, 10f, boxPaint)

        val textWidth = labelTextPaint.measureText(title)
        val padH = 12f
        val pillH = 44f
        val pillTop = (t - pillH).coerceAtLeast(0f)
        val pillRight = (l + textWidth + padH * 2f).coerceAtMost(width.toFloat())
        labelBgPaint.color = color
        canvas.drawRoundRect(l, pillTop, pillRight, pillTop + pillH, 8f, 8f, labelBgPaint)
        canvas.drawText(title, l + padH, pillTop + pillH - 11f, labelTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val vx = event.x
        val vy = event.y
        val showLine = !isStaticPhoto && countMode == CountMode.LINE_CROSSING

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (showLine && isNearLine(vx, vy)) {
                    draggingLine = true
                    return true
                }
                if (manualTapEnabled) {
                    val (nx, ny) = mapViewToNorm(vx, vy)
                    onManualTap?.invoke(nx, ny)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingLine) {
                    val (nx, ny) = mapViewToNorm(vx, vy)
                    val newPos = (if (lineHorizontal) ny else nx).coerceIn(0.18f, 0.82f)
                    linePos = newPos
                    onLineMoved?.invoke(newPos)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingLine) {
                    draggingLine = false
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun isNearLine(vx: Float, vy: Float): Boolean {
        val tolerance = 48f
        return if (lineHorizontal) {
            val (_, ly) = mapNormToView(0.5f, linePos)
            abs(vy - ly) <= tolerance
        } else {
            val (lx, _) = mapNormToView(linePos, 0.5f)
            abs(vx - lx) <= tolerance
        }
    }

    fun findPinNear(normX: Float, normY: Float, maxDistNorm: Float = 0.06f): ManualPin? {
        return manualPins.minByOrNull {
            hypot((it.normX - normX).toDouble(), (it.normY - normY).toDouble()).toFloat()
        }?.takeIf {
            hypot((it.normX - normX).toDouble(), (it.normY - normY).toDouble()).toFloat() <= maxDistNorm
        }
    }
}
