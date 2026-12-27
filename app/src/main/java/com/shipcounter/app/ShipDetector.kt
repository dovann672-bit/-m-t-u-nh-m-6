package com.shipcounter.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Trinh nhan dien tau bang TensorFlow Lite / LiteRT.
 * Ho tro:
 * - Dinh dang input NHWC [1, H, W, 3] hoac NCHW [1, 3, H, W], FLOAT32 / UINT8 / INT8.
 * - Dinh dang output YOLOv8/v11 [1, 4+C, N] hoac [1, N, 4+C] va YOLOv5 [1, N, 5+C].
 * - Loc rieng cac lop tau thuyen neu dung model COCO (80 lop, boat = 8).
 */
class ShipDetector(private val context: Context) {

    private var interpreter: Interpreter? = null
    private var labels: List<String> = emptyList()
    private var shipClassIndices: Set<Int> = emptySet()

    private var inputWidth: Int = 640
    private var inputHeight: Int = 640
    private var isNchw: Boolean = false
    private var inputType: DataType = DataType.FLOAT32
    private var inputScale: Float = 1f
    private var inputZeroPoint: Int = 0

    private var outputShape: IntArray = IntArray(0)
    private var outputType: DataType = DataType.FLOAT32
    private var outputScale: Float = 1f
    private var outputZeroPoint: Int = 0

    private var inputBuffer: ByteBuffer? = null
    private var outputBuffer: ByteBuffer? = null
    private var intPixels: IntArray = IntArray(0)

    var modelDescription: String = "Chưa có model AI"
        private set

    val isReady: Boolean
        get() = interpreter != null

    init {
        loadDefaultLabels()
        // Thu nap model tu bo nho rieng (nguoi dung da chon truoc do), sau do den assets/model.tflite
        val localModel = File(context.filesDir, LOCAL_MODEL_NAME)
        if (localModel.exists() && localModel.length() > 0) {
            loadFromFile(localModel, "Model nội bộ (${localModel.name})")
        } else {
            loadFromAsset(DEFAULT_ASSET_MODEL)
        }
    }

    private fun loadDefaultLabels() {
        try {
            val loaded = context.assets.open(DEFAULT_LABELS_ASSET).bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
            }
            if (loaded.isNotEmpty()) {
                labels = loaded
                shipClassIndices = detectShipClassIndices(loaded)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Khong doc duoc labels.txt: ${e.message}")
            labels = emptyList()
            shipClassIndices = emptySet()
        }
    }

    private fun detectShipClassIndices(list: List<String>): Set<Int> {
        val keywords = listOf(
            "boat", "ship", "vessel", "ferry", "barge", "tug", "canoe", "kayak",
            "sailboat", "yacht", "cargo", "tanker", "fishing", "trawler", "sampan",
            "tàu", "thuyền", "sà lan", "cano", "ghe"
        )
        val matched = mutableSetOf<Int>()
        for ((idx, raw) in list.withIndex()) {
            val lower = raw.lowercase()
            if (keywords.any { lower.contains(it) }) {
                matched.add(idx)
            }
        }
        // Neu file nhan khong chua tu khoa tau (vd model chuyen biet dat ten lop la "class_0"), giu toan bo lop
        return if (matched.isNotEmpty()) matched else list.indices.toSet()
    }

    private fun loadFromAsset(assetName: String): Boolean {
        return try {
            val assetList = context.assets.list("")?.toList().orEmpty()
            if (!assetList.contains(assetName)) {
                modelDescription = "Chưa có model.tflite (đang dùng chế độ Chạm để đếm)"
                false
            } else {
                val afd = context.assets.openFd(assetName)
                FileInputStream(afd.fileDescriptor).use { fis ->
                    val mapped = fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                    configureInterpreter(mapped, "Asset: $assetName")
                }
                true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Khong nap duoc model tu asset: ${e.message}", e)
            modelDescription = "Lỗi nạp asset: ${e.message}"
            false
        }
    }

    fun loadFromFile(file: File, description: String = file.name): Boolean {
        return try {
            FileInputStream(file).use { fis ->
                val mapped = fis.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length())
                configureInterpreter(mapped, description)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Khong nap duoc model tu file: ${e.message}", e)
            modelDescription = "Lỗi nạp model: ${e.message}"
            false
        }
    }

    private fun configureInterpreter(modelBuffer: ByteBuffer, description: String) {
        close()
        val options = Interpreter.Options().apply {
            setNumThreads(4)
        }
        val interp = Interpreter(modelBuffer, options)
        val inTensor = interp.getInputTensor(0)
        val inShape = inTensor.shape() // [1, H, W, 3] hoac [1, 3, H, W]

        require(inShape.size == 4) { "Định dạng đầu vào model không hỗ trợ: ${inShape.contentToString()}" }
        if (inShape[1] == 3 && inShape[3] != 3) {
            isNchw = true
            inputHeight = inShape[2]
            inputWidth = inShape[3]
        } else {
            isNchw = false
            inputHeight = inShape[1]
            inputWidth = inShape[2]
        }

        inputType = inTensor.dataType()
        inputScale = inTensor.quantizationParams().scale
        inputZeroPoint = inTensor.quantizationParams().zeroPoint

        val outTensor = interp.getOutputTensor(0)
        outputShape = outTensor.shape()
        outputType = outTensor.dataType()
        outputScale = outTensor.quantizationParams().scale
        outputZeroPoint = outTensor.quantizationParams().zeroPoint

        inputBuffer = ByteBuffer.allocateDirect(inTensor.numBytes()).order(ByteOrder.nativeOrder())
        outputBuffer = ByteBuffer.allocateDirect(outTensor.numBytes()).order(ByteOrder.nativeOrder())
        intPixels = IntArray(inputWidth * inputHeight)

        interpreter = interp
        modelDescription = "AI sẵn sàng: $description (${inputWidth}x${inputHeight})"
        Log.i(TAG, "Model loaded: in=${inShape.contentToString()} ($inputType) out=${outputShape.contentToString()} ($outputType)")
    }

    @Synchronized
    fun detect(bitmap: Bitmap, confidenceThreshold: Float): List<Detection> {
        val interp = interpreter ?: return emptyList()
        val inBuf = inputBuffer ?: return emptyList()
        val outBuf = outputBuffer ?: return emptyList()

        val resized = if (bitmap.width == inputWidth && bitmap.height == inputHeight) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, inputWidth, inputHeight, true)
        }

        fillInputBuffer(resized, inBuf)
        if (resized !== bitmap) {
            resized.recycle()
        }

        outBuf.rewind()
        interp.run(inBuf, outBuf)
        outBuf.rewind()

        val floats = readOutputAsFloats(outBuf)
        val rawDetections = parseYoloOutput(floats, confidenceThreshold)
        return applyNms(rawDetections, IOU_NMS_THRESHOLD, MAX_DETECTIONS)
    }

    private fun fillInputBuffer(bitmap: Bitmap, buffer: ByteBuffer) {
        buffer.rewind()
        bitmap.getPixels(intPixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)
        val pixelCount = inputWidth * inputHeight

        when (inputType) {
            DataType.FLOAT32 -> {
                if (isNchw) {
                    for (i in 0 until pixelCount) {
                        buffer.putFloat(((intPixels[i] shr 16) and 0xFF) / 255f)
                    }
                    for (i in 0 until pixelCount) {
                        buffer.putFloat(((intPixels[i] shr 8) and 0xFF) / 255f)
                    }
                    for (i in 0 until pixelCount) {
                        buffer.putFloat((intPixels[i] and 0xFF) / 255f)
                    }
                } else {
                    for (i in 0 until pixelCount) {
                        val p = intPixels[i]
                        buffer.putFloat(((p shr 16) and 0xFF) / 255f)
                        buffer.putFloat(((p shr 8) and 0xFF) / 255f)
                        buffer.putFloat((p and 0xFF) / 255f)
                    }
                }
            }
            DataType.UINT8, DataType.INT8 -> {
                val useScale = inputScale > 0f
                val isSigned = inputType == DataType.INT8
                fun quantize(ch: Int): Byte {
                    val v = if (useScale) {
                        ((ch / 255f) / inputScale + inputZeroPoint).toInt()
                    } else {
                        if (isSigned) ch - 128 else ch
                    }
                    val clamped = if (isSigned) v.coerceIn(-128, 127) else v.coerceIn(0, 255)
                    return clamped.toByte()
                }
                if (isNchw) {
                    for (i in 0 until pixelCount) buffer.put(quantize((intPixels[i] shr 16) and 0xFF))
                    for (i in 0 until pixelCount) buffer.put(quantize((intPixels[i] shr 8) and 0xFF))
                    for (i in 0 until pixelCount) buffer.put(quantize(intPixels[i] and 0xFF))
                } else {
                    for (i in 0 until pixelCount) {
                        val p = intPixels[i]
                        buffer.put(quantize((p shr 16) and 0xFF))
                        buffer.put(quantize((p shr 8) and 0xFF))
                        buffer.put(quantize(p and 0xFF))
                    }
                }
            }
            else -> {
                Log.w(TAG, "Input DataType khong ho tro: $inputType")
            }
        }
        buffer.rewind()
    }

    private fun readOutputAsFloats(buffer: ByteBuffer): FloatArray {
        return when (outputType) {
            DataType.FLOAT32 -> {
                val fb = buffer.asFloatBuffer()
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                arr
            }
            DataType.UINT8 -> {
                val arr = FloatArray(buffer.remaining())
                val scale = if (outputScale > 0f) outputScale else 1f
                for (i in arr.indices) {
                    val q = buffer.get().toInt() and 0xFF
                    arr[i] = (q - outputZeroPoint) * scale
                }
                arr
            }
            DataType.INT8 -> {
                val arr = FloatArray(buffer.remaining())
                val scale = if (outputScale > 0f) outputScale else 1f
                for (i in arr.indices) {
                    val q = buffer.get().toInt()
                    arr[i] = (q - outputZeroPoint) * scale
                }
                arr
            }
            else -> FloatArray(0)
        }
    }

    private fun parseYoloOutput(data: FloatArray, threshold: Float): List<Detection> {
        if (outputShape.size != 3 || data.isEmpty()) return emptyList()

        val dim1 = outputShape[1]
        val dim2 = outputShape[2]

        // YOLOv8/v11 TFLite thuong la [1, 4+C, N] (vd [1, 84, 8400]) -> dim1 < dim2
        val channelsFirst = dim1 < dim2
        val numFeatures = if (channelsFirst) dim1 else dim2
        val numBoxes = if (channelsFirst) dim2 else dim1
        if (numFeatures < 5 || numBoxes <= 0) return emptyList()

        // Nhan biet model co cot objectness (YOLOv5) hay khong (YOLOv8/v11)
        val hasObjectness = when {
            labels.isNotEmpty() && numFeatures == labels.size + 5 -> true
            labels.isNotEmpty() && numFeatures == labels.size + 4 -> false
            numFeatures == 85 -> true
            numFeatures == 84 -> false
            else -> false
        }

        val scoreStart = if (hasObjectness) 5 else 4
        val numClasses = numFeatures - scoreStart
        if (numClasses <= 0) return emptyList()

        // Co loc rieng lop tau khong? (chi loc khi so lop model khop file labels.txt hoac la COCO 80 lop)
        val filterMarineOnly =
            (labels.isNotEmpty() && numClasses == labels.size) || (numClasses == 80)
        val allowedSet = if (numClasses == labels.size && shipClassIndices.isNotEmpty()) {
            shipClassIndices
        } else if (numClasses == 80) {
            setOf(8) // COCO class 8 = boat
        } else {
            null
        }

        // Tu dong phat hien toa do dang chuan hoa (0..1) hay pixel (0..inputSize)
        var maxCoord = 0f
        val sampleCount = min(numBoxes, 200)
        for (i in 0 until sampleCount) {
            val v = if (channelsFirst) data[2 * numBoxes + i] else data[i * numFeatures + 2]
            if (v > maxCoord) maxCoord = v
        }
        val coordScaleX = if (maxCoord <= 2f) 1f else (1f / inputWidth.toFloat())
        val coordScaleY = if (maxCoord <= 2f) 1f else (1f / inputHeight.toFloat())

        val results = mutableListOf<Detection>()

        for (i in 0 until numBoxes) {
            val objConf = if (hasObjectness) {
                if (channelsFirst) data[4 * numBoxes + i] else data[i * numFeatures + 4]
            } else {
                1f
            }
            if (hasObjectness && objConf < threshold) continue

            var bestClass = -1
            var bestScore = 0f
            for (c in 0 until numClasses) {
                if (filterMarineOnly && allowedSet != null && !allowedSet.contains(c)) continue
                val clsScore = if (channelsFirst) {
                    data[(scoreStart + c) * numBoxes + i]
                } else {
                    data[i * numFeatures + (scoreStart + c)]
                }
                val finalScore = clsScore * objConf
                if (finalScore > bestScore) {
                    bestScore = finalScore
                    bestClass = c
                }
            }

            if (bestClass < 0 || bestScore < threshold) continue

            val cx = (if (channelsFirst) data[i] else data[i * numFeatures]) * coordScaleX
            val cy = (if (channelsFirst) data[numBoxes + i] else data[i * numFeatures + 1]) * coordScaleY
            val w = (if (channelsFirst) data[2 * numBoxes + i] else data[i * numFeatures + 2]) * coordScaleX
            val h = (if (channelsFirst) data[3 * numBoxes + i] else data[i * numFeatures + 3]) * coordScaleY

            if (w <= 0.005f || h <= 0.005f) continue

            val left = (cx - w / 2f).coerceIn(0f, 1f)
            val top = (cy - h / 2f).coerceIn(0f, 1f)
            val right = (cx + w / 2f).coerceIn(0f, 1f)
            val bottom = (cy + h / 2f).coerceIn(0f, 1f)
            if (right <= left || bottom <= top) continue

            val label = when {
                numClasses == labels.size && bestClass < labels.size -> {
                    val raw = labels[bestClass]
                    if (raw.equals("boat", ignoreCase = true)) "Tàu" else raw
                }
                numClasses == 80 && bestClass == 8 -> "Tàu"
                else -> "Tàu"
            }

            results.add(Detection(RectF(left, top, right, bottom), bestScore, bestClass, label))
        }

        return results
    }

    private fun applyNms(detections: List<Detection>, iouThreshold: Float, maxOutput: Int): List<Detection> {
        val sorted = detections.sortedByDescending { it.score }
        val kept = mutableListOf<Detection>()

        for (candidate in sorted) {
            var suppressed = false
            for (existing in kept) {
                if (computeIoU(candidate.box, existing.box) > iouThreshold) {
                    suppressed = true
                    break
                }
            }
            if (!suppressed) {
                kept.add(candidate)
                if (kept.size >= maxOutput) break
            }
        }
        return kept
    }

    fun close() {
        try {
            interpreter?.close()
        } catch (_: Exception) {
        }
        interpreter = null
    }

    companion object {
        private const val TAG = "ShipDetector"
        const val DEFAULT_ASSET_MODEL = "model.tflite"
        const val DEFAULT_LABELS_ASSET = "labels.txt"
        const val LOCAL_MODEL_NAME = "model.tflite"
        private const val IOU_NMS_THRESHOLD = 0.45f
        private const val MAX_DETECTIONS = 100

        fun computeIoU(a: RectF, b: RectF): Float {
            val interLeft = max(a.left, b.left)
            val interTop = max(a.top, b.top)
            val interRight = min(a.right, b.right)
            val interBottom = min(a.bottom, b.bottom)
            val interW = max(0f, interRight - interLeft)
            val interH = max(0f, interBottom - interTop)
            val interArea = interW * interH
            val areaA = max(0f, a.width()) * max(0f, a.height())
            val areaB = max(0f, b.width()) * max(0f, b.height())
            val union = areaA + areaB - interArea
            return if (union <= 1e-6f) 0f else interArea / union
        }
    }
}
