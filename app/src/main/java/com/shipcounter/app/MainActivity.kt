package com.shipcounter.app

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var staticImageView: ImageView
    private lateinit var overlayView: OverlayView

    private lateinit var tvTotalLabel: TextView
    private lateinit var tvTotalCount: TextView
    private lateinit var tvBreakdown: TextView
    private lateinit var tvSubCounts: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvThreshold: TextView

    private lateinit var btnMode: Button
    private lateinit var btnRotateLine: Button
    private lateinit var btnPause: Button
    private lateinit var btnReset: Button
    private lateinit var btnPickPhoto: Button
    private lateinit var btnLoadModel: Button
    private lateinit var btnExportCsv: Button
    private lateinit var btnMinusOne: Button
    private lateinit var btnPlusOne: Button
    private lateinit var btnManualTap: Button
    private lateinit var seekThreshold: SeekBar

    private lateinit var detector: ShipDetector
    private val tracker = ShipTracker()
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val isProcessingFrame = AtomicBoolean(false)

    private var countMode: CountMode = CountMode.LINE_CROSSING
    private var isPaused: Boolean = false
    private var isShowingPhoto: Boolean = false
    private var confidenceThreshold: Float = 0.40f

    private var activeCount: Int = 0
    private var manualAdjust: Int = 0
    private var staticPhotoAiCount: Int = 0
    private var nextManualPinId: Int = 1
    private val manualPins = mutableListOf<ManualPin>()
    private val logEvents = mutableListOf<CountLogEvent>()
    private var lastStaticBitmap: Bitmap? = null

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
            } else {
                tvStatus.text = getString(R.string.camera_permission_needed)
                Toast.makeText(this, getString(R.string.camera_permission_needed), Toast.LENGTH_LONG).show()
            }
        }

    private val photoPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                handlePickedPhoto(uri)
            }
        }

    private val modelPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                handlePickedModel(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        detector = ShipDetector(this)

        // Neu chua co model AI, tu dong bat che do cham tay de dung duoc ngay
        if (!detector.isReady) {
            overlayView.manualTapEnabled = true
            btnManualTap.text = getString(R.string.btn_manual_tap_on)
        }
        tvStatus.text = detector.modelDescription

        setupControls()
        updateCountersUi()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun bindViews() {
        previewView = findViewById(R.id.previewView)
        staticImageView = findViewById(R.id.staticImageView)
        overlayView = findViewById(R.id.overlayView)

        tvTotalLabel = findViewById(R.id.tvTotalLabel)
        tvTotalCount = findViewById(R.id.tvTotalCount)
        tvBreakdown = findViewById(R.id.tvBreakdown)
        tvSubCounts = findViewById(R.id.tvSubCounts)
        tvStatus = findViewById(R.id.tvStatus)
        tvThreshold = findViewById(R.id.tvThreshold)

        btnMode = findViewById(R.id.btnMode)
        btnRotateLine = findViewById(R.id.btnRotateLine)
        btnPause = findViewById(R.id.btnPause)
        btnReset = findViewById(R.id.btnReset)
        btnPickPhoto = findViewById(R.id.btnPickPhoto)
        btnLoadModel = findViewById(R.id.btnLoadModel)
        btnExportCsv = findViewById(R.id.btnExportCsv)
        btnMinusOne = findViewById(R.id.btnMinusOne)
        btnPlusOne = findViewById(R.id.btnPlusOne)
        btnManualTap = findViewById(R.id.btnManualTap)
        seekThreshold = findViewById(R.id.seekThreshold)
    }

    private fun setupControls() {
        overlayView.countMode = countMode
        overlayView.onManualTap = { nx, ny ->
            handleManualTap(nx, ny)
        }

        btnMode.setOnClickListener {
            countMode = if (countMode == CountMode.LINE_CROSSING) {
                CountMode.CURRENT_FRAME
            } else {
                CountMode.LINE_CROSSING
            }
            overlayView.countMode = countMode
            btnMode.text = if (countMode == CountMode.LINE_CROSSING) {
                getString(R.string.btn_mode_line)
            } else {
                getString(R.string.btn_mode_live)
            }
            overlayView.invalidate()
            updateCountersUi()
        }

        btnRotateLine.setOnClickListener {
            overlayView.lineHorizontal = !overlayView.lineHorizontal
            overlayView.invalidate()
            val dir = if (overlayView.lineHorizontal) "Ngang (kéo lên/xuống)" else "Dọc (kéo trái/phải)"
            Toast.makeText(this, "Vạch đếm: $dir", Toast.LENGTH_SHORT).show()
        }

        btnPause.setOnClickListener {
            if (isShowingPhoto) {
                switchBackToCamera()
            } else {
                isPaused = !isPaused
                btnPause.text = if (isPaused) {
                    getString(R.string.btn_resume)
                } else {
                    getString(R.string.btn_pause)
                }
                if (isPaused) {
                    overlayView.manualTapEnabled = true
                    btnManualTap.text = getString(R.string.btn_manual_tap_on)
                    tvStatus.text = "Đã tạm dừng khung hình — chạm vào tàu sót để chấm M1, M2..."
                } else {
                    tvStatus.text = detector.modelDescription
                }
            }
        }

        btnReset.setOnClickListener {
            tracker.reset()
            activeCount = 0
            manualAdjust = 0
            staticPhotoAiCount = 0
            manualPins.clear()
            nextManualPinId = 1
            logEvents.clear()
            overlayView.setManualPins(emptyList())
            updateCountersUi()
            Toast.makeText(this, "Đã đặt lại bộ đếm về 0", Toast.LENGTH_SHORT).show()
        }

        btnPickPhoto.setOnClickListener {
            if (isShowingPhoto) {
                switchBackToCamera()
            } else {
                photoPickerLauncher.launch(arrayOf("image/*"))
            }
        }

        btnLoadModel.setOnClickListener {
            modelPickerLauncher.launch(arrayOf("*/*"))
        }

        btnExportCsv.setOnClickListener {
            exportCsvLog()
        }

        btnMinusOne.setOnClickListener {
            manualAdjust -= 1
            logEvents.add(CountLogEvent(System.currentTimeMillis(), "THU_CONG_-1", 0, "Điều chỉnh", 1f))
            updateCountersUi()
        }

        btnPlusOne.setOnClickListener {
            manualAdjust += 1
            logEvents.add(CountLogEvent(System.currentTimeMillis(), "THU_CONG_+1", 0, "Điều chỉnh", 1f))
            updateCountersUi()
        }

        btnManualTap.setOnClickListener {
            overlayView.manualTapEnabled = !overlayView.manualTapEnabled
            btnManualTap.text = if (overlayView.manualTapEnabled) {
                getString(R.string.btn_manual_tap_on)
            } else {
                getString(R.string.btn_manual_tap_off)
            }
            val msg = if (overlayView.manualTapEnabled) {
                "Chạm màn hình để đánh dấu tàu M1, M2... (chạm lại để xoá)"
            } else {
                "Đã tắt chế độ chấm tay"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        seekThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 20 + progress // 20%..90%
                confidenceThreshold = pct / 100f
                tvThreshold.text = "Ngưỡng: $pct%"
                if (isShowingPhoto) {
                    val bmp = lastStaticBitmap
                    if (bmp != null) {
                        runDetectionOnStaticPhoto(bmp)
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun handleManualTap(nx: Float, ny: Float) {
        val existing = overlayView.findPinNear(nx, ny)
        if (existing != null) {
            manualPins.remove(existing)
        } else {
            val pin = ManualPin(nextManualPinId++, nx, ny)
            manualPins.add(pin)
            logEvents.add(CountLogEvent(System.currentTimeMillis(), "CHAM_TAY", pin.id, "Thủ công", 1f))
        }
        overlayView.setManualPins(manualPins.toList())
        updateCountersUi()
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val analyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()

            analyzer.setAnalyzer(cameraExecutor) { imageProxy ->
                analyzeFrame(imageProxy)
            }

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analyzer
                )
            } catch (e: Exception) {
                runOnUiThread {
                    tvStatus.text = "Lỗi khởi động camera: ${e.message}"
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        if (isPaused || isShowingPhoto || !detector.isReady || !isProcessingFrame.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }

        try {
            val bitmap = imageProxyToRotatedBitmap(imageProxy)
            val width = bitmap.width
            val height = bitmap.height

            val detections = detector.detect(bitmap, confidenceThreshold)
            bitmap.recycle()

            val snap = tracker.update(
                detections = detections,
                lineHorizontal = overlayView.lineHorizontal,
                linePos = overlayView.linePos
            )

            runOnUiThread {
                if (!isPaused && !isShowingPhoto) {
                    activeCount = snap.activeCount
                    if (snap.newEvents.isNotEmpty()) {
                        logEvents.addAll(snap.newEvents)
                    }
                    overlayView.setLiveState(snap.confirmedTracks, width, height)
                    updateCountersUi()
                }
            }
        } catch (e: Exception) {
            runOnUiThread {
                tvStatus.text = "Lỗi nhận diện: ${e.message}"
            }
        } finally {
            isProcessingFrame.set(false)
            imageProxy.close()
        }
    }

    private fun imageProxyToRotatedBitmap(imageProxy: ImageProxy): Bitmap {
        val plane = imageProxy.planes[0]
        val buffer = plane.buffer
        buffer.rewind()

        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val w = imageProxy.width
        val h = imageProxy.height

        val rawBitmap = if (rowStride == w * pixelStride && pixelStride == 4) {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(buffer)
            }
        } else {
            val rowBytes = w * 4
            val tightBuffer = java.nio.ByteBuffer.allocateDirect(rowBytes * h)
            val rowTemp = ByteArray(rowBytes)
            val maxReadable = buffer.capacity()
            for (y in 0 until h) {
                val srcPos = y * rowStride
                val available = (maxReadable - srcPos).coerceAtLeast(0)
                val toRead = minOf(rowBytes, available)
                if (toRead > 0) {
                    buffer.position(srcPos)
                    buffer.get(rowTemp, 0, toRead)
                }
                if (toRead < rowBytes) {
                    java.util.Arrays.fill(rowTemp, toRead, rowBytes, 0.toByte())
                }
                tightBuffer.put(rowTemp)
            }
            tightBuffer.rewind()
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(tightBuffer)
            }
        }

        val rot = imageProxy.imageInfo.rotationDegrees
        if (rot == 0) return rawBitmap

        val matrix = Matrix().apply { postRotate(rot.toFloat()) }
        val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
        rawBitmap.recycle()
        return rotated
    }

    private fun handlePickedPhoto(uri: Uri) {
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
            var sample = 1
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxDim / sample > 1600) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            }
            if (bitmap == null) {
                Toast.makeText(this, "Không đọc được file ảnh", Toast.LENGTH_SHORT).show()
                return
            }

            isShowingPhoto = true
            isPaused = true
            manualPins.clear()
            nextManualPinId = 1
            overlayView.setManualPins(emptyList())

            val prevBitmap = lastStaticBitmap
            lastStaticBitmap = bitmap

            previewView.visibility = View.GONE
            staticImageView.visibility = View.VISIBLE
            staticImageView.setImageBitmap(bitmap)
            prevBitmap?.recycle()
            btnPickPhoto.text = getString(R.string.btn_live_cam)
            btnPause.text = getString(R.string.btn_live_cam)

            runDetectionOnStaticPhoto(bitmap)
        } catch (e: Exception) {
            Toast.makeText(this, "Lỗi mở ảnh: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun runDetectionOnStaticPhoto(bitmap: Bitmap) {
        if (!detector.isReady) {
            staticPhotoAiCount = 0
            overlayView.setStaticPhotoState(emptyList(), bitmap.width, bitmap.height)
            overlayView.manualTapEnabled = true
            btnManualTap.text = getString(R.string.btn_manual_tap_on)
            tvStatus.text = "Ảnh đã mở — chưa có model AI. Chạm vào từng tàu để đánh dấu M1, M2..."
            updateCountersUi()
            return
        }

        cameraExecutor.execute {
            val sorted = detector.detect(bitmap, confidenceThreshold)
                .sortedBy { it.box.centerX() }
            runOnUiThread {
                staticPhotoAiCount = sorted.size
                overlayView.setStaticPhotoState(sorted, bitmap.width, bitmap.height)
                tvStatus.text = "Phát hiện ${sorted.size} tàu trên ảnh (có thể kéo ngưỡng hoặc chạm chấm thêm)"
                updateCountersUi()
            }
        }
    }

    private fun switchBackToCamera() {
        isShowingPhoto = false
        isPaused = false
        staticImageView.visibility = View.GONE
        previewView.visibility = View.VISIBLE
        staticImageView.setImageDrawable(null)
        btnPickPhoto.text = getString(R.string.btn_pick_photo)
        btnPause.text = getString(R.string.btn_pause)
        tvStatus.text = detector.modelDescription
        updateCountersUi()
    }

    private fun handlePickedModel(uri: Uri) {
        cameraExecutor.execute {
            try {
                val destFile = File(filesDir, ShipDetector.LOCAL_MODEL_NAME)
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                }
                val ok = detector.loadFromFile(destFile, "Model đã nạp (${destFile.length() / 1024} KB)")
                runOnUiThread {
                    tvStatus.text = detector.modelDescription
                    Toast.makeText(
                        this,
                        if (ok) "Đã nạp model AI thành công!" else "File .tflite không hợp lệ",
                        Toast.LENGTH_LONG
                    ).show()
                    if (isShowingPhoto && lastStaticBitmap != null) {
                        runDetectionOnStaticPhoto(lastStaticBitmap!!)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Lỗi nạp file model: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun updateCountersUi() {
        val pinCount = manualPins.size
        if (isShowingPhoto) {
            val total = (staticPhotoAiCount + pinCount + manualAdjust).coerceAtLeast(0)
            tvTotalLabel.text = "TỔNG TRÊN ẢNH"
            tvTotalCount.text = total.toString()
            tvBreakdown.text = "AI thấy: $staticPhotoAiCount  |  Chấm tay: $pinCount"
            tvSubCounts.text = "Bù thủ công: ${if (manualAdjust >= 0) "+$manualAdjust" else manualAdjust}"
            return
        }

        when (countMode) {
            CountMode.LINE_CROSSING -> {
                val totalCross = (tracker.inCount + tracker.outCount + pinCount + manualAdjust).coerceAtLeast(0)
                tvTotalLabel.text = "TỔNG QUA VẠCH (VÀO + RA)"
                tvTotalCount.text = totalCross.toString()
            }
            CountMode.CURRENT_FRAME -> {
                val totalNow = (activeCount + pinCount + manualAdjust).coerceAtLeast(0)
                tvTotalLabel.text = "TỔNG TÀU HIỆN TẠI"
                tvTotalCount.text = totalNow.toString()
            }
        }

        tvBreakdown.text = "Đang thấy: $activeCount  |  Vào: ${tracker.inCount}  |  Ra: ${tracker.outCount}"
        val adjTxt = if (manualAdjust >= 0) "+$manualAdjust" else manualAdjust.toString()
        tvSubCounts.text = "Duy nhất: ${tracker.totalUniqueCount}  |  Chấm tay: $pinCount  |  Bù: $adjTxt"
    }

    private fun exportCsvLog() {
        val tsName = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "dem_tau_$tsName.csv"
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

        val sb = StringBuilder()
        sb.appendLine("ThoiGian,SuKien,MaTau,Loai,DoTinCay")
        for (ev in logEvents) {
            sb.appendLine(
                "${sdf.format(Date(ev.timestampMs))},${ev.eventType},#${ev.shipId},${ev.label},${"%.2f".format(ev.confidence)}"
            )
        }
        sb.appendLine()
        sb.appendLine("TongKet,DangThay=$activeCount,Vao=${tracker.inCount},Ra=${tracker.outCount},DuyNhat=${tracker.totalUniqueCount},ChamTay=${manualPins.size},Bu=$manualAdjust")

        val bytes = sb.toString().toByteArray(Charsets.UTF_8)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    Toast.makeText(this, "Đã lưu vào Downloads/$fileName", Toast.LENGTH_LONG).show()
                    return
                }
            }
            val fallbackFile = File(getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), fileName)
            FileOutputStream(fallbackFile).use { it.write(bytes) }
            Toast.makeText(this, "Đã lưu: ${fallbackFile.absolutePath}", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Lỗi lưu CSV: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        detector.close()
        staticImageView.setImageDrawable(null)
        lastStaticBitmap?.recycle()
        lastStaticBitmap = null
    }
}
