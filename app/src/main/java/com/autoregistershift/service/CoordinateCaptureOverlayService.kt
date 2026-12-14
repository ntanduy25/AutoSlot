package com.autoregistershift.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.util.CoordinateConverter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@SuppressLint("SetTextI18n")
class CoordinateCaptureOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var marker: View? = null
    private var captureJob: Job? = null
    private var captureGeneration = 0L

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val generation = ++captureGeneration
        captureJob?.cancel()
        marker?.let { runCatching { windowManager.removeView(it) } }
        marker = null
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Chưa có quyền hiển thị nút nổi", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        val pointId = intent?.getStringExtra(EXTRA_POINT_ID) ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        captureJob = scope.launch {
            val repository = SettingsRepository(applicationContext)
            val settings = repository.settings.first()
            val point = settings.coordinates.firstOrNull { it.id == pointId } ?: return@launch stopSelf()
            if (generation != captureGeneration) return@launch
            runCatching {
                showMarker(point.name, point.xRatio, point.yRatio) { xRatio, yRatio ->
                    if (generation == captureGeneration) {
                        captureJob = scope.launch {
                            repository.update { current ->
                                current.copy(
                                    coordinates = current.coordinates.map {
                                        if (it.id == pointId) it.copy(xRatio = xRatio, yRatio = yRatio) else it
                                    }
                                )
                            }
                            Toast.makeText(applicationContext, "Đã lưu ${point.name}", Toast.LENGTH_SHORT).show()
                            stopSelf(startId)
                        }
                    }
                }
            }.onFailure {
                Toast.makeText(applicationContext, "Không thể hiển thị điểm đặt; hãy kiểm tra quyền nút nổi", Toast.LENGTH_LONG).show()
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        marker?.let { runCatching { windowManager.removeView(it) } }
        marker = null
        scope.cancel()
        super.onDestroy()
    }

    private fun showMarker(
        name: String,
        xRatio: Float,
        yRatio: Float,
        onSave: (Float, Float) -> Unit
    ) {
        val density = resources.displayMetrics.density
        val (screenWidth, screenHeight) = screenSize()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(8, 5, 8, 5)
            background = GradientDrawable().apply {
                cornerRadius = 12 * density
                setColor(Color.argb(230, 28, 33, 48))
                setStroke((2 * density).toInt(), Color.rgb(108, 140, 255))
            }
        }
        val label = TextView(this).apply {
            text = "$name\nKéo dấu ⊕ đến vị trí"
            setTextColor(Color.WHITE)
            textSize = 11f
            gravity = Gravity.CENTER
        }
        val crosshair = TextView(this).apply {
            text = "⊕"
            setTextColor(Color.rgb(255, 190, 60))
            textSize = 42f
            gravity = Gravity.CENTER
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(context).apply {
                text = "Lưu"
                textSize = 10f
                isAllCaps = false
                setOnClickListener {
                    // Screen coordinates include system insets and the label/actions around the marker.
                    val location = IntArray(2)
                    crosshair.getLocationOnScreen(location)
                    val centerX = location[0] + crosshair.width / 2f
                    val centerY = location[1] + crosshair.height / 2f
                    val (currentWidth, currentHeight) = screenSize()
                    isEnabled = false
                    onSave(
                        CoordinateConverter.toRatio(centerX, currentWidth),
                        CoordinateConverter.toRatio(centerY, currentHeight)
                    )
                }
            })
            addView(Button(context).apply {
                text = "Hủy"
                textSize = 10f
                isAllCaps = false
                setOnClickListener { stopSelf() }
            })
        }
        panel.addView(label)
        panel.addView(crosshair)
        panel.addView(actions)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = CoordinateConverter.toReal(xRatio, screenWidth) - (70 * density).toInt()
            y = CoordinateConverter.toReal(yRatio, screenHeight) - (70 * density).toInt()
        }
        addDragBehavior(crosshair, panel)
        windowManager.addView(panel, params)
        marker = panel
        panel.post {
            if (marker !== panel) return@post
            val location = IntArray(2)
            crosshair.getLocationOnScreen(location)
            params.x += CoordinateConverter.toReal(xRatio, screenWidth) -
                (location[0] + crosshair.width / 2)
            params.y += CoordinateConverter.toReal(yRatio, screenHeight) -
                (location[1] + crosshair.height / 2)
            runCatching { windowManager.updateViewLayout(panel, params) }
                .onFailure { stopSelf() }
        }
    }

    private lateinit var params: WindowManager.LayoutParams

    private fun addDragBehavior(handle: View, panel: View) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false
        handle.isClickable = true
        handle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    moved = moved || kotlin.math.abs(event.rawX - initialTouchX) > 4f ||
                        kotlin.math.abs(event.rawY - initialTouchY) > 4f
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    runCatching { windowManager.updateViewLayout(panel, params) }
                        .onFailure { stopSelf() }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) handle.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun screenSize(): Pair<Int, Int> =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            @Suppress("DEPRECATION")
            resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        }

    companion object {
        const val EXTRA_POINT_ID = "point_id"
    }
}
