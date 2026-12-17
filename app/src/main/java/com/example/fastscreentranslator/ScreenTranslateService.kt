package com.example.fastscreentranslator

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.*
import kotlin.math.abs

class ScreenTranslateService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: VietnameseOverlayView
    private lateinit var bubbleView: TextView
    private lateinit var bubbleParams: WindowManager.LayoutParams

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val cache = TranslationCache(2500)

    @Volatile
    private var isTranslatingEnabled = true

    @Volatile
    private var isProcessing = false
    private var lastProcessTime = 0L

    // Giảm 1/3 độ phân giải -> Giảm 89% số điểm ảnh -> Tốc độ OCR < 80ms
    private val scaleFactor = 3
    private var reusableBitmap: Bitmap? = null

    private val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    private val translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.CHINESE)
            .setTargetLanguage(TranslateLanguage.VIETNAMESE)
            .build()
    )

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        setupOverlayView()
        setupFloatingBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        val data = intent.getParcelableExtra<Intent>("DATA") ?: return START_NOT_STICKY

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpManager.getMediaProjection(resultCode, data)

        startScreenCapture()
        return START_STICKY
    }

    private fun setupOverlayView() {
        overlayView = VietnameseOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        windowManager.addView(overlayView, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingBubble() {
        bubbleView = TextView(this).apply {
            text = "中→V"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            alpha = 0.65f
            background = createBubbleBackground(true)
        }

        val sizePx = (48 * resources.displayMetrics.density).toInt()
        bubbleParams = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = resources.displayMetrics.heightPixels / 3
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false
        var touchDownTime = 0L

        bubbleView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams.x
                    initialY = bubbleParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    touchDownTime = System.currentTimeMillis()
                    bubbleView.alpha = 0.95f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        isDragging = true
                        bubbleParams.x = initialX + dx
                        bubbleParams.y = initialY + dy
                        windowManager.updateViewLayout(bubbleView, bubbleParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    bubbleView.alpha = 0.65f
                    val pressDuration = System.currentTimeMillis() - touchDownTime

                    if (!isDragging) {
                        if (pressDuration > 800) {
                            Toast.makeText(this, "Đã thoát trình dịch màn hình", Toast.LENGTH_SHORT).show()
                            stopSelf()
                        } else {
                            toggleTranslation()
                        }
                    } else {
                        val screenWidth = resources.displayMetrics.widthPixels
                        bubbleParams.x = if (bubbleParams.x + sizePx / 2 < screenWidth / 2) 16 else screenWidth - sizePx - 16
                        windowManager.updateViewLayout(bubbleView, bubbleParams)
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(bubbleView, bubbleParams)
    }

    private fun toggleTranslation() {
        isTranslatingEnabled = !isTranslatingEnabled
        bubbleView.background = createBubbleBackground(isTranslatingEnabled)
        if (isTranslatingEnabled) {
            cache.resetFrameState()
            bubbleView.text = "中→V"
        } else {
            bubbleView.text = "TẮT"
            overlayView.updateTranslations(emptyList())
        }
    }

    private fun createBubbleBackground(active: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (active) Color.argb(210, 16, 185, 129) else Color.argb(180, 90, 90, 95))
            setStroke(3, Color.argb(160, 255, 255, 255))
        }
    }

    private fun startScreenCapture() {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels / scaleFactor
        val height = metrics.heightPixels / scaleFactor
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val handlerThread = HandlerThread("FastCaptureThread").apply { start() }
        val handler = Handler(handlerThread.looper)

        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener

            if (!isTranslatingEnabled) {
                image.close()
                return@setOnImageAvailableListener
            }

            val currentTime = System.currentTimeMillis()
            if (isProcessing || currentTime - lastProcessTime < 90) {
                image.close()
                return@setOnImageAvailableListener
            }

            isProcessing = true
            lastProcessTime = currentTime

            val bitmap = copyImageToReusableBitmap(image, width, height)
            image.close()

            if (bitmap != null) {
                if (!cache.hasFrameChanged(bitmap)) {
                    isProcessing = false
                    return@setOnImageAvailableListener
                }
                processFrame(bitmap)
            } else {
                isProcessing = false
            }
        }, handler)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "FastTranslatorDisplay", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )
    }

    private fun copyImageToReusableBitmap(image: android.media.Image, width: Int, height: Int): Bitmap? {
        val planes = image.planes
        val buffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride

        if (reusableBitmap == null || reusableBitmap?.width != paddedWidth || reusableBitmap?.height != height) {
            reusableBitmap?.recycle()
            reusableBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        }
        reusableBitmap?.copyPixelsFromBuffer(buffer)
        return Bitmap.createBitmap(reusableBitmap!!, 0, 0, width, height)
    }

    private fun processFrame(bitmap: Bitmap) {
        val inputImage = InputImage.fromBitmap(bitmap, 0)

        recognizer.process(inputImage)
            .addOnSuccessListener { visionText ->
                if (!isTranslatingEnabled) {
                    isProcessing = false
                    return@addOnSuccessListener
                }

                serviceScope.launch {
                    val jobs = visionText.textBlocks.map { block ->
                        async {
                            val originalText = block.text.replace("\n", "").trim()
                            val box = block.boundingBox
                            if (box != null && originalText.isNotEmpty() && containsChinese(originalText)) {
                                val translated = getCachedOrTranslate(originalText)
                                val scaledRect = Rect(
                                    box.left * scaleFactor,
                                    box.top * scaleFactor,
                                    box.right * scaleFactor,
                                    box.bottom * scaleFactor
                                )
                                TranslatedItem(scaledRect, translated)
                            } else null
                        }
                    }

                    val results = jobs.awaitAll().filterNotNull()

                    withContext(Dispatchers.Main) {
                        if (isTranslatingEnabled) {
                            overlayView.updateTranslations(results)
                        }
                    }
                    isProcessing = false
                }
            }
            .addOnFailureListener {
                isProcessing = false
            }
    }

    private fun containsChinese(text: String): Boolean {
        return text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
    }

    private suspend fun getCachedOrTranslate(chineseText: String): String {
        cache.get(chineseText)?.let { return it }

        val result = suspendCancellableCoroutine<String> { cont ->
            translator.translate(chineseText)
                .addOnSuccessListener { cont.resume(it) {} }
                .addOnFailureListener { cont.resume(chineseText) {} }
        }
        cache.put(chineseText, result)
        return result
    }

    private fun startForegroundNotification() {
        val channelId = "fast_translator_channel"
        val channel = NotificationChannel(channelId, "Dịch Nhanh Trung - Việt", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        val notification = Notification.Builder(this, channelId)
            .setContentTitle("Dịch màn hình đang chạy")
            .setContentText("Chạm bong bóng nổi để bật/tắt, nhấn giữ để thoát")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .build()
        startForeground(1, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        virtualDisplay?.release()
        mediaProjection?.stop()
        if (::overlayView.isInitialized) windowManager.removeView(overlayView)
        if (::bubbleView.isInitialized) windowManager.removeView(bubbleView)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

data class TranslatedItem(val rect: Rect, val translatedText: String)

class VietnameseOverlayView(context: Context) : View(context) {
    private var items: List<TranslatedItem> = emptyList()

    private val bgPaint = Paint().apply {
        color = Color.argb(225, 18, 18, 22)
        style = Paint.Style.FILL
    }

    private val textPaint = TextPaint().apply {
        color = Color.WHITE
        isAntiAlias = true
        typeface = Typeface.DEFAULT_BOLD
    }

    fun updateTranslations(newItems: List<TranslatedItem>) {
        this.items = newItems
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (item in items) {
            val boxWidth = item.rect.width().coerceAtLeast(70)
            textPaint.textSize = (item.rect.height() * 0.48f).coerceIn(26f, 44f)

            val staticLayout = StaticLayout.Builder
                .obtain(item.translatedText, 0, item.translatedText.length, textPaint, boxWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.05f)
                .setIncludePad(false)
                .build()

            val finalHeight = maxOf(item.rect.height(), staticLayout.height + 10)
            val bgRect = RectF(
                item.rect.left.toFloat() - 4f,
                item.rect.top.toFloat() - 4f,
                (item.rect.left + boxWidth).toFloat() + 8f,
                (item.rect.top + finalHeight).toFloat() + 4f
            )

            canvas.drawRoundRect(bgRect, 8f, 8f, bgPaint)

            canvas.save()
            canvas.translate(item.rect.left.toFloat() + 4f, item.rect.top.toFloat() + 4f)
            staticLayout.draw(canvas)
            canvas.restore()
        }
    }
}
