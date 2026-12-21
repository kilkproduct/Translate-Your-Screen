package com.translatescreen.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.graphics.drawable.GradientDrawable
import com.translatescreen.MainActivity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Button
import android.graphics.Color
import androidx.core.app.NotificationCompat
import com.translatescreen.TysApplication
import com.translatescreen.pipeline.SessionState
import com.translatescreen.pipeline.DiagnosticStep
import com.translatescreen.pipeline.FrameProcessor
import com.translatescreen.pipeline.OverlayView
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class ScreenTranslationService : Service() {
    companion object {
        const val ACTION_START = "com.translatescreen.action.START"
        const val ACTION_STOP = "com.translatescreen.action.STOP"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        private const val CHANNEL_ID = "screen_translation"
        private const val NOTIFICATION_ID = 4102
    }

    private val busy = AtomicBoolean(false)
    private val frameGeneration = AtomicLong(0)
    private val sceneGuard = FrameChangeGuard()
    private var lastAppVisible: Boolean? = null
    @Volatile private var processorGeneration = -1L
    private val frameLock = Any()
    @Volatile private var acceptingFrames = false
    private var frameCompletion: CompletableDeferred<Unit>? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var overlay: OverlayView? = null
    private var floatingMenu: LinearLayout? = null
    @Volatile private var excludedControlBounds: Rect? = null
    @Volatile private var translationEnabled = true
    private var menuTicker: Runnable? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var processor: FrameProcessor? = null
    @Volatile private var frameJob: Job? = null
    private var windowManager: WindowManager? = null
    private var width = 0
    private var height = 0
    private var density = 0
    private val mainHandler by lazy { Handler(mainLooper) }
    private val displayManager by lazy { getSystemService(DisplayManager::class.java) }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) { if (displayId == 0 && projection != null) resizeCapture() }
    }
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { Handler(mainLooper).post { stopSelf() } }
    }

    private val errorHandler = CoroutineExceptionHandler { _, error ->
        val app = application as TysApplication
        app.telemetry.update { copy(lastError = (error.message ?: error.javaClass.simpleName).take(180), capture = "Error") }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + errorHandler)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        worker = HandlerThread("tys-screen-capture").apply { start() }
        windowManager = getSystemService(WindowManager::class.java)
        displayManager.registerDisplayListener(displayListener, mainHandler)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            (application as TysApplication).telemetry.transitionSession(SessionState.STOPPING)
            stopSelf(); return START_NOT_STICKY
        }
        if (projection != null) return START_STICKY
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
            else intent?.getParcelableExtra(EXTRA_PROJECTION_DATA)
        if (resultCode == 0 || data == null) {
            val telemetry = (application as TysApplication).telemetry
            telemetry.transitionSession(SessionState.ERROR)
            telemetry.update { copy(lastError = "Screen-capture consent is required", capture = "Error") }
            stopSelf(); return START_NOT_STICKY
        }
        (application as TysApplication).telemetry.transitionSession(SessionState.STARTING)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(NOTIFICATION_ID, buildNotification())
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            projection?.registerCallback(projectionCallback, Handler(worker!!.looper))
            startCapture()
        } catch (error: Exception) {
            (application as TysApplication).telemetry.transitionSession(SessionState.ERROR)
            (application as TysApplication).telemetry.update { copy(lastError = "Screen capture could not start: ${(error.message ?: error.javaClass.simpleName).take(120)}", capture = "Error") }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        check(Build.VERSION.SDK_INT >= 26) { "Android 8.0 or newer is required" }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager!!.defaultDisplay.getRealMetrics(metrics)
        width = metrics.widthPixels; height = metrics.heightPixels; density = metrics.densityDpi
        (application as TysApplication).telemetry.update { copy(captureWidth = width, captureHeight = height, captureDensity = density) }
        check(width > 0 && height > 0) { "Display size is invalid" }
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val prefs = getSharedPreferences("translation", MODE_PRIVATE)
        val source = prefs.getString("source", "zh") ?: "zh"
        val target = prefs.getString("target", "en") ?: "en"
        val app = application as TysApplication
        app.telemetry.update { copy(sessionSource = source, sessionTarget = target) }
        processor = FrameProcessor(source, target, app.translator, app.telemetry) { layers, generation ->
            app.telemetry.update { copy(overlaySubmissions = overlaySubmissions + 1) }
            mainHandler.post {
                val currentOverlay = overlay
                // A result can return long after rotation or a scene change.
                // Never paint pixels from an obsolete frame over the new app.
                if (currentOverlay != null && generation == frameGeneration.get() && !app.activityVisible && translationEnabled) {
                    currentOverlay.update(layers)
                    app.telemetry.update { copy(overlayUpdatesApplied = overlayUpdatesApplied + 1) }
                } else {
                    app.telemetry.update { copy(staleUpdatesSuppressed = staleUpdatesSuppressed + 1) }
                }
            }
        }
        addOverlay()
        addFloatingMenu()
        synchronized(frameLock) { acceptingFrames = true }
        reader!!.setOnImageAvailableListener({ sourceReader -> onFrame(sourceReader) }, Handler(worker!!.looper))
        display = projection!!.createVirtualDisplay(
            "TranslateYourScreen", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, Handler(worker!!.looper)
        )
        app.telemetry.sessionStarted()
        app.telemetry.update {
            copy(
                capture = "Active · MediaProjection",
                activeBackend = "Translation model provider not initialized; Rust image kernels CPU; Canvas overlay ${if (overlay?.isHardwareAccelerated == true) "hardware" else "software/unavailable"}",
                acceleratorAvailability = acceleratorSummary()
            )
        }
    }

    private fun resizeCapture() {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(metrics) ?: return
        if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) return
        if (metrics.widthPixels == width && metrics.heightPixels == height && metrics.densityDpi == density) return
        (application as TysApplication).telemetry.update { copy(resizeInvalidations = resizeInvalidations + 1) }
        invalidateFrame()
        val replacement = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 3)
        replacement.setOnImageAvailableListener({ sourceReader -> onFrame(sourceReader) }, Handler(worker!!.looper))
        display?.resize(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        display?.setSurface(replacement.surface)
        val old = reader
        reader = replacement
        width = metrics.widthPixels; height = metrics.heightPixels; density = metrics.densityDpi
        (application as TysApplication).telemetry.update { copy(captureWidth = width, captureHeight = height, captureDensity = density) }
        clampFloatingMenu()
        old?.setOnImageAvailableListener(null, null)
        old?.close()
    }

    private fun onFrame(sourceReader: ImageReader) {
        val image = try { sourceReader.acquireLatestImage() } catch (_: IllegalStateException) { null } ?: return
        val app = application as TysApplication
        val telemetry = app.telemetry
        telemetry.onFrameCaptured()
        val ownActivityVisible = app.activityVisible
        if (lastAppVisible != ownActivityVisible) {
            lastAppVisible = ownActivityVisible
            telemetry.update { copy(activityVisibilityInvalidations = activityVisibilityInvalidations + 1) }
            invalidateFrame()
            sceneGuard.reset(null)
        }
        // Never OCR the app's own controls and later paint them over another app.
        if (ownActivityVisible) { telemetry.update { copy(framesOwnActivity = framesOwnActivity + 1) }; image.close(); return }
        val acquiredAt = System.nanoTime()
        if (image.timestamp > 0L && image.timestamp <= acquiredAt) telemetry.stage("captureDelivery", (acquiredAt - image.timestamp) / 1_000_000)
        val sample = sampleFrame(image)
        if (busy.get() && sceneGuard.hasChanged(sample, android.os.SystemClock.elapsedRealtime())) {
            telemetry.update { copy(sceneInvalidations = sceneInvalidations + 1) }
            sceneGuard.reset(null)
            invalidateFrame()
        }
        val (completion, wasBusy) = synchronized(frameLock) {
            when {
                !acceptingFrames || !translationEnabled -> null to false
                !busy.compareAndSet(false, true) -> null to true
                else -> CompletableDeferred<Unit>().also { frameCompletion = it } to false
            }
        }
        if (completion == null) {
            if (!translationEnabled) telemetry.update { copy(framesPaused = framesPaused + 1) }
            if (wasBusy) telemetry.update { copy(framesDropped = framesDropped + 1) }
            image.close(); return
        }
        sceneGuard.reset(sample)
        val generation = frameGeneration.get()
        telemetry.beginStep(DiagnosticStep.FRAME_CONVERSION)
        val conversionStarted = System.nanoTime()
        val bitmap = try { imageToBitmap(image).also { telemetry.endStep(DiagnosticStep.FRAME_CONVERSION) } } catch (error: Exception) {
            telemetry.endStep(DiagnosticStep.FRAME_CONVERSION, false, error)
            telemetry.update { copy(lastError = "Frame conversion failed: ${(error.message ?: "unknown").take(100)}") }
            null
        } finally { image.close() }
        telemetry.stage("captureConversion", (System.nanoTime() - conversionStarted).coerceAtLeast(0) / 1_000_000)
        if (bitmap == null) { completeFrame(completion); return }
        val activeProcessor = processor
        if (activeProcessor == null) { bitmap.recycle(); completeFrame(completion); return }
        frameJob = scope.launch {
            val frameStarted = System.nanoTime()
            telemetry.beginStep(DiagnosticStep.FRAME)
            try {
                if (processorGeneration != generation) {
                    activeProcessor.invalidate()
                    processorGeneration = generation
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                activeProcessor.process(bitmap, generation, excludedControlBounds?.let { Rect(it) })
                telemetry.endStep(DiagnosticStep.FRAME)
            }
            catch (error: CancellationException) { telemetry.endStep(DiagnosticStep.FRAME, false, error); telemetry.update { copy(frameCancellations = frameCancellations + 1) }; throw error }
            catch (error: Exception) { telemetry.endStep(DiagnosticStep.FRAME, false, error); telemetry.update { copy(frameErrors = frameErrors + 1, lastError = (error.message ?: error.javaClass.simpleName).take(180)) } }
            catch (error: LinkageError) { telemetry.endStep(DiagnosticStep.FRAME, false, error); telemetry.update { copy(frameErrors = frameErrors + 1, lastError = "Native library is unavailable") } }
            finally { telemetry.stage("frameProcessing", (System.nanoTime() - frameStarted).coerceAtLeast(0) / 1_000_000); if (!bitmap.isRecycled) bitmap.recycle(); completeFrame(completion) }
        }.also { job -> job.invokeOnCompletion { if (!bitmap.isRecycled) bitmap.recycle(); completeFrame(completion) } }
    }

    private fun invalidateFrame() {
        frameGeneration.incrementAndGet()
        frameJob?.cancel()
        mainHandler.post { overlay?.update(emptyList()) }
    }

    /** A small in-memory sample, never persisted or included in diagnostics. */
    private fun sampleFrame(image: Image): IntArray? {
        val plane = image.planes.firstOrNull() ?: return null
        if (plane.pixelStride < 3 || image.width <= 0 || image.height <= 0) return null
        val buffer = plane.buffer.duplicate()
        val base = buffer.position()
        val result = IntArray(144)
        for (y in 0 until 12) for (x in 0 until 12) {
            val px = (x * 2 + 1) * image.width / 24
            val py = (y * 2 + 1) * image.height / 24
            val offset = base.toLong() + py.toLong() * plane.rowStride + px.toLong() * plane.pixelStride
            if (offset < 0 || offset + 2 >= buffer.limit()) return null
            val i = offset.toInt()
            result[y * 12 + x] = (buffer.get(i).toInt() and 255) or
                ((buffer.get(i + 1).toInt() and 255) shl 8) or
                ((buffer.get(i + 2).toInt() and 255) shl 16)
        }
        return result
    }

    private fun completeFrame(completion: CompletableDeferred<Unit>) {
        synchronized(frameLock) {
            if (frameCompletion === completion) {
                frameCompletion = null
                busy.set(false)
            }
        }
        completion.complete(Unit)
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes.firstOrNull() ?: error("Screen frame has no image plane")
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        require(pixelStride == 4 && rowStride >= image.width * pixelStride) { "Unsupported screen pixel layout" }
        val paddedWidth = rowStride / pixelStride
        val required = rowStride.toLong() * image.height
        require(required <= Int.MAX_VALUE) { "Screen image exceeds supported buffer size" }
        val input = plane.buffer.duplicate()
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        if (input.remaining() >= required) {
            padded.copyPixelsFromBuffer(input)
        } else {
            // Some producers omit padding after the last row.
            val bytes = ByteArray(required.toInt())
            input.get(bytes, 0, minOf(input.remaining(), bytes.size))
            padded.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
        }
        if (paddedWidth == image.width) return padded
        val crop = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        return crop
    }

    private fun addOverlay() {
        val manager = windowManager ?: error("Window manager is unavailable")
        val view = OverlayView(this, (application as TysApplication).telemetry)
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val maxTouchOpacity = if (Build.VERSION.SDK_INT >= 31) getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch else 1f
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START; x = 0; y = 0
            // Android 12+ restricts touch pass-through through opaque application overlays.
            alpha = if (Build.VERSION.SDK_INT >= 31) minOf(0.8f, maxTouchOpacity) else 1f
        }
        manager.addView(view, params)
        (application as TysApplication).telemetry.update { copy(overlayWindowAlpha = params.alpha) }
        overlay = view
    }

    private fun clampFloatingMenu() {
        val view = floatingMenu ?: return
        val params = menuParams ?: return
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(metrics) ?: return
        val margin = (8 * resources.displayMetrics.density).toInt()
        val viewWidth = if (view.width > 0) view.width else (52 * resources.displayMetrics.density).toInt()
        val viewHeight = if (view.height > 0) view.height else (52 * resources.displayMetrics.density).toInt()
        params.x = params.x.coerceIn(margin, (metrics.widthPixels - viewWidth - margin).coerceAtLeast(margin))
        params.y = params.y.coerceIn(margin, (metrics.heightPixels - viewHeight - margin).coerceAtLeast(margin))
        windowManager?.updateViewLayout(view, params)
        view.post { updateControlBounds(view) }
    }

    private fun updateControlBounds(view: View) {
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val padding = (4 * resources.displayMetrics.density).toInt()
        excludedControlBounds = Rect(location[0] - padding, location[1] - padding, location[0] + view.width + padding, location[1] + view.height + padding)
    }

    private fun addFloatingMenu() {
        val manager = windowManager ?: return
        val scale = resources.displayMetrics.density
        fun dp(value: Int) = (value * scale + .5f).toInt()
        fun background(color: Int, radius: Int) = GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; elevation = dp(6).toFloat() }
        val bubble = TextView(this).apply {
            text = "文A"; textSize = 16f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(0, 55, 58)); background = background(Color.rgb(132, 211, 213), 28)
            contentDescription = "Translation controls; drag to move"
        }
        root.addView(bubble, LinearLayout.LayoutParams(dp(52), dp(52)))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = background(Color.rgb(24, 38, 38), 16)
            visibility = View.GONE
        }
        val status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f; maxLines = 4 }
        val toggle = Button(this).apply { text = "Pause translation"; isAllCaps = false; minHeight = dp(48) }
        val settings = Button(this).apply { text = "Open app"; isAllCaps = false; minHeight = dp(48) }
        val stop = Button(this).apply { text = "Stop session"; isAllCaps = false; minHeight = dp(48) }
        panel.addView(status); panel.addView(toggle); panel.addView(settings); panel.addView(stop)
        root.addView(panel, LinearLayout.LayoutParams(dp(208), LinearLayout.LayoutParams.WRAP_CONTENT))
        toggle.setOnClickListener {
            translationEnabled = !translationEnabled
            (application as TysApplication).telemetry.transitionSession(if (translationEnabled) SessionState.ACTIVE else SessionState.PAUSED)
            (application as TysApplication).telemetry.update { copy(pauseInvalidations = pauseInvalidations + 1) }
            invalidateFrame()
            toggle.text = if (translationEnabled) "Pause translation" else "Resume translation"
        }
        settings.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        stop.setOnClickListener { stopSelf() }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = (width - dp(60)).coerceAtLeast(dp(8)); y = dp(100) }
        menuParams = params
        manager.addView(root, params)
        floatingMenu = root
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> updateControlBounds(view) }
        root.post { updateControlBounds(root) }
        bubble.setOnClickListener {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            bubble.contentDescription = if (panel.visibility == View.VISIBLE) "Collapse translation controls" else "Translation controls; drag to move"
            root.post { clampFloatingMenu() }
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragged = false
        bubble.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; startX = params.x; startY = params.y; dragged = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX; val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) dragged = true
                    if (dragged) { params.x = startX + dx.toInt(); params.y = startY + dy.toInt(); clampFloatingMenu() }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) bubble.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        val telemetry = (application as TysApplication).telemetry
        val ticker = object : Runnable {
            override fun run() {
                telemetry.tickRates()
                val state = telemetry.snapshots.value
                val rate = state.captureFps?.let { "%.1f".format(it) } ?: "—"
                status.text = (if (translationEnabled) "Translation active" else "Translation paused") +
                    "\nCapture $rate fps" + (if (state.lastError != null) "\nIssue: ${state.lastError.take(80)}" else "")
                mainHandler.postDelayed(this, 1000)
            }
        }
        menuTicker = ticker
        mainHandler.post(ticker)
    }

    private fun buildNotification(): Notification {
        val stop = Intent(this, ScreenTranslationService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(this, 81, stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Screen translation is active")
            .setContentText("On-device processing, tap Stop to end")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "Stop", pending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Screen translation", NotificationManager.IMPORTANCE_LOW).apply { description = "Visible while screen capture is active" }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun acceleratorSummary(): String {
        val hasNnapi = Build.VERSION.SDK_INT >= 27 && packageManager.hasSystemFeature("android.hardware.neuralnetworks")
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it.isNotBlank() } ?: Build.HARDWARE else Build.HARDWARE
        val neural = if (hasNnapi) "NNAPI feature reported; provider initialization attempted at model load" else "NNAPI feature not reported"
        return "SoC: ${soc.take(80)}; $neural; GPU identity and utilization are not exposed"
    }

    private fun stopResources() {
        val app = application as? TysApplication
        app?.telemetry?.transitionSession(SessionState.STOPPING)
        app?.telemetry?.sessionStopped()
        menuTicker?.let { mainHandler.removeCallbacks(it) }; menuTicker = null
        floatingMenu?.let { runCatching { windowManager?.removeView(it) } }; floatingMenu = null; menuParams = null; excludedControlBounds = null
        app?.telemetry?.update { copy(capture = "Stopped", changeDetection = "Stopped", textDetection = "Stopped", recognition = "Stopped", translation = "Stopped", reconstruction = "Stopped", rendering = "Stopped", activeBackend = "Not running") }
        val pendingCompletion = synchronized(frameLock) {
            acceptingFrames = false
            frameCompletion
        }
        val oldProcessor = processor
        processor = null
        val pendingFrame = frameJob
        overlay?.let { view -> view.update(emptyList()); runCatching { windowManager?.removeView(view) } }
        overlay = null
        display?.release(); display = null
        reader?.setOnImageAvailableListener(null, null); reader?.close(); reader = null
        projection?.unregisterCallback(projectionCallback); projection?.stop(); projection = null
        busy.set(false)
        if (oldProcessor != null) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                pendingCompletion?.await()
                pendingFrame?.join()
                oldProcessor.close()
                app?.closeTranslatorIfInitialized()
            }
        }
    }

    override fun onDestroy() {
        runCatching { displayManager.unregisterDisplayListener(displayListener) }
        scope.cancel()
        stopResources()
        worker?.quitSafely(); worker = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
