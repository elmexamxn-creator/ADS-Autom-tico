package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Toolbar flotante compacta, arrastrable y minimizable inspirada en Image Clicker:
 * - Minimizar (burbuja circular con borde lima en el borde de la pantalla)
 * - Pausar / Reanudar
 * - Detener (STOP)
 * - Paso Anterior (<)
 * - Paso Siguiente (>)
 * - Contador en vivo (Paso X/Y • MM:SS • Ejecutando/Pausado)
 * Además dibuja un círculo rojo indicador (FLAG_NOT_TOUCHABLE) durante 500 ms antes de cada clic.
 */
class LiveAuditOverlay(
    private val context: Context,
    private val onEmergencyStop: () -> Unit,
    private val onTogglePause: () -> Unit = {},
    private val onStepPrev: () -> Unit = {},
    private val onStepNext: () -> Unit = {},
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var barView: View? = null
    private var barParams: WindowManager.LayoutParams? = null
    private var expandedRow: LinearLayout? = null
    private var bubbleView: View? = null

    private var stepTextView: TextView? = null
    private var timerTextView: TextView? = null
    private var statusTextView: TextView? = null
    private var statusDotView: View? = null
    private var pauseBtnView: TextView? = null
    private var indicatorView: View? = null

    private var isMinimized: Boolean = false
    private var isPaused: Boolean = false
    private var sessionStartMs: Long = 0L
    private var currentStepNum: Int = 0
    private var totalStepsCount: Int = 0
    private var lastActionLabel: String = "Ejecutando"
    private var savedBarX: Int = 0
    private var savedBarY: Int = 0

    private val timerTicker = object : Runnable {
        override fun run() {
            if (barView == null) return
            updateTimerText()
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    private fun overlayWindowType(): Int {
        return if (Settings.canDrawOverlays(context)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
    }

    fun showOrUpdateBar(actionLabel: String) {
        updateExecutionState(
            step = currentStepNum,
            total = totalStepsCount,
            statusLabel = actionLabel,
            paused = isPaused,
        )
    }

    fun updateExecutionState(
        step: Int,
        total: Int,
        statusLabel: String,
        paused: Boolean = isPaused,
    ) {
        mainHandler.post {
            currentStepNum = step.coerceAtLeast(0)
            totalStepsCount = total.coerceAtLeast(0)
            lastActionLabel = statusLabel
            isPaused = paused

            if (barView == null) {
                createAndAttachBar()
            }
            applyExecutionLabels()
        }
    }

    fun setPausedState(paused: Boolean) {
        mainHandler.post {
            isPaused = paused
            applyExecutionLabels()
        }
    }

    private fun applyExecutionLabels() {
        val stepCounter = if (totalStepsCount > 0) {
            "Paso $currentStepNum/$totalStepsCount"
        } else {
            "Paso $currentStepNum"
        }
        stepTextView?.text = stepCounter
        statusTextView?.text = if (isPaused) {
            "Pausado"
        } else {
            lastActionLabel.take(18).ifBlank { "Ejecutando" }
        }
        statusDotView?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (isPaused) "#FFB547" else "#D2F52C"))
        }
        pauseBtnView?.text = if (isPaused) "▶" else "❚❚"
        pauseBtnView?.setTextColor(Color.parseColor(if (isPaused) "#D2F52C" else "#F1F5F9"))
        updateTimerText()
    }

    private fun updateTimerText() {
        val elapsedSec = ((System.currentTimeMillis() - sessionStartMs) / 1_000L).coerceAtLeast(0L)
        val mins = elapsedSec / 60L
        val secs = elapsedSec % 60L
        timerTextView?.text = String.format("%02d:%02d", mins, secs)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createAndAttachBar() {
        val wm = windowManager ?: return
        sessionStartMs = System.currentTimeMillis()
        isMinimized = false

        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // Burbuja circular (icono de Minimizar cuando está expandida / Restaurar cuando está minimizada)
        val bubble = TextView(context).apply {
            text = "⌖"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#D2F52C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#F00A101C"))
                setStroke(dp(2f).toInt(), Color.parseColor("#D2F52C"))
            }
        }
        val bubbleSize = dp(40f).toInt()
        bubbleView = bubble

        // Contenedor principal expandido (pill oscuro estilo Image Clicker)
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = dp(6f).toInt()
            val padV = dp(5f).toInt()
            setPadding(padH, padV, dp(10f).toInt(), padV)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00F172A"))
                cornerRadius = dp(999f)
                setStroke(dp(1.2f).toInt(), Color.parseColor("#2C3E5B"))
            }
        }
        expandedRow = pill

        val pauseBtn = createCircleControlButton("❚❚", "#1B283E", "#F1F5F9") {
            isPaused = !isPaused
            applyExecutionLabels()
            onTogglePause()
        }
        pauseBtnView = pauseBtn

        val stopBtn = createCircleControlButton("■", "#4C1D1D", "#FF5C5C") {
            dismissInternal()
            onEmergencyStop()
        }

        val prevBtn = createCircleControlButton("‹", "#1B283E", "#F1F5F9") {
            onStepPrev()
        }

        val nextBtn = createCircleControlButton("›", "#1B283E", "#F1F5F9") {
            onStepNext()
        }

        // Columna de contador + reloj + estado
        val infoCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f).toInt(), 0, dp(2f).toInt(), 0)
        }
        val topInfoRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val stepTv = TextView(context).apply {
            text = "Paso 0"
            setTextColor(Color.parseColor("#D2F52C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(0, 0, dp(6f).toInt(), 0)
        }
        val timerTv = TextView(context).apply {
            text = "00:00"
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        }
        stepTextView = stepTv
        timerTextView = timerTv
        topInfoRow.addView(stepTv)
        topInfoRow.addView(timerTv)

        val bottomInfoRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#D2F52C"))
            }
        }
        statusDotView = dot
        val statusTv = TextView(context).apply {
            text = "Ejecutando"
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            maxLines = 1
        }
        statusTextView = statusTv
        bottomInfoRow.addView(
            dot,
            LinearLayout.LayoutParams(dp(7f).toInt(), dp(7f).toInt()).apply {
                marginEnd = dp(4f).toInt()
            },
        )
        bottomInfoRow.addView(statusTv)

        infoCol.addView(topInfoRow)
        infoCol.addView(bottomInfoRow)

        val btnLp = {
            LinearLayout.LayoutParams(dp(34f).toInt(), dp(34f).toInt()).apply {
                marginStart = dp(4f).toInt()
            }
        }

        pill.addView(bubble, LinearLayout.LayoutParams(bubbleSize, bubbleSize))
        pill.addView(pauseBtn, btnLp())
        pill.addView(stopBtn, btnLp())
        pill.addView(prevBtn, btnLp())
        pill.addView(nextBtn, btnLp())
        pill.addView(infoCol)

        wrapper.addView(pill)

        val (screenW, screenH) = getScreenSize()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW * 0.04f).roundToInt().coerceAtLeast(8)
            y = (screenH * 0.06f).roundToInt().coerceAtLeast(dp(32f).toInt())
        }
        savedBarX = params.x
        savedBarY = params.y

        // Arrastrar toda la barra con el dedo
        val barDragListener = makeDragListener(wm, wrapper, params, onTap = null)
        pill.setOnTouchListener(barDragListener)
        infoCol.setOnTouchListener(barDragListener)

        // Burbuja: toque corto minimiza/restaura; arrastre mueve libremente
        val bubbleDragListener = makeDragListener(wm, wrapper, params) {
            toggleMinimize(wm, wrapper, params)
        }
        bubble.setOnTouchListener(bubbleDragListener)

        runCatching {
            wm.addView(wrapper, params)
            barView = wrapper
            barParams = params
            mainHandler.removeCallbacks(timerTicker)
            mainHandler.post(timerTicker)
        }.onFailure { err ->
            CycleStateHolder.appendLog("No se pudo mostrar barra flotante: ${err.localizedMessage}")
        }
    }

    private fun toggleMinimize(
        wm: WindowManager,
        wrapper: LinearLayout,
        params: WindowManager.LayoutParams,
    ) {
        val pill = expandedRow ?: return
        val bubble = bubbleView ?: return
        val (sw, sh) = getScreenSize()

        isMinimized = !isMinimized
        if (isMinimized) {
            savedBarX = params.x
            savedBarY = params.y
            // Sacar controles y dejar únicamente la burbuja compacta en el borde
            for (i in 1 until pill.childCount) {
                pill.getChildAt(i).visibility = View.GONE
            }
            pill.setPadding(0, 0, 0, 0)
            pill.background = null
            params.x = if (params.x + bubble.width / 2 > sw / 2) {
                (sw - dp(48f).toInt()).coerceAtLeast(0)
            } else {
                dp(6f).toInt()
            }
            params.y = params.y.coerceIn(dp(24f).toInt(), (sh - dp(60f).toInt()).coerceAtLeast(24))
        } else {
            for (i in 1 until pill.childCount) {
                pill.getChildAt(i).visibility = View.VISIBLE
            }
            pill.setPadding(dp(6f).toInt(), dp(5f).toInt(), dp(10f).toInt(), dp(5f).toInt())
            pill.background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00F172A"))
                cornerRadius = dp(999f)
                setStroke(dp(1.2f).toInt(), Color.parseColor("#2C3E5B"))
            }
            params.x = savedBarX.coerceIn(0, (sw - dp(260f).toInt()).coerceAtLeast(0))
            params.y = savedBarY.coerceIn(dp(24f).toInt(), (sh - dp(72f).toInt()).coerceAtLeast(24))
        }
        runCatching { wm.updateViewLayout(wrapper, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDragListener(
        wm: WindowManager,
        targetView: View,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)?,
    ): View.OnTouchListener {
        return object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downRawX = 0f
            private var downRawY = 0f
            private var moved = false
            private val touchSlop = dp(6f)

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        downRawX = event.rawX
                        downRawY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            moved = true
                        }
                        val (sw, sh) = getScreenSize()
                        params.x = (startX + dx.roundToInt()).coerceIn(0, (sw - targetView.width).coerceAtLeast(0))
                        params.y = (startY + dy.roundToInt()).coerceIn(0, (sh - targetView.height).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(targetView, params) }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved && onTap != null) {
                            onTap()
                        }
                        return true
                    }
                    else -> return false
                }
            }
        }
    }

    private fun createCircleControlButton(
        symbol: String,
        bgHex: String,
        textHex: String,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = symbol
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(textHex))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(bgHex))
        }
        setOnClickListener { onClick() }
    }

    /**
     * Dibuja un círculo rojo semitransparente (FLAG_NOT_TOUCHABLE) en (x,y) durante 500ms antes de tocar.
     */
    suspend fun showGestureIndicatorAndWait(
        normX: Int,
        normY: Int,
        normX2: Int = normX,
        normY2: Int = normY,
        isSwipe: Boolean = false,
        durationMs: Long = TAP_INDICATOR_DURATION_MS,
    ) {
        mainHandler.post {
            removeIndicatorInternal()
            val wm = windowManager ?: return@post
            val (screenW, screenH) = getScreenSize()
            val px1 = (normX.coerceIn(0, 1000) / 1000f * screenW)
            val py1 = (normY.coerceIn(0, 1000) / 1000f * screenH)
            val px2 = (normX2.coerceIn(0, 1000) / 1000f * screenW)
            val py2 = (normY2.coerceIn(0, 1000) / 1000f * screenH)

            val view = GestureIndicatorView(
                context = context,
                x1 = px1,
                y1 = py1,
                x2 = px2,
                y2 = py2,
                isSwipe = isSwipe,
                radiusPx = dp(24f),
            )
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }

            runCatching {
                wm.addView(view, params)
                indicatorView = view
            }
        }
        try {
            delay(durationMs)
        } finally {
            mainHandler.post { removeIndicatorInternal() }
        }
    }

    fun dismiss() {
        mainHandler.post { dismissInternal() }
    }

    private fun dismissInternal() {
        mainHandler.removeCallbacks(timerTicker)
        removeIndicatorInternal()
        val wm = windowManager
        barView?.let { v -> runCatching { wm?.removeView(v) } }
        barView = null
        barParams = null
        expandedRow = null
        bubbleView = null
        stepTextView = null
        timerTextView = null
        statusTextView = null
        statusDotView = null
        pauseBtnView = null
        isMinimized = false
        isPaused = false
    }

    private fun removeIndicatorInternal() {
        val wm = windowManager
        indicatorView?.let { v -> runCatching { wm?.removeView(v) } }
        indicatorView = null
    }

    private fun getScreenSize(): Pair<Int, Int> {
        val wm = windowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    private fun dp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        context.resources.displayMetrics,
    )

    private class GestureIndicatorView(
        context: Context,
        private val x1: Float,
        private val y1: Float,
        private val x2: Float,
        private val y2: Float,
        private val isSwipe: Boolean,
        private val radiusPx: Float,
    ) : View(context) {

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 239, 68, 68)
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(245, 239, 68, 68)
            style = Paint.Style.STROKE
            strokeWidth = (radiusPx * 0.14f).roundToInt().toFloat().coerceAtLeast(3f)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (isSwipe) {
                canvas.drawLine(x1, y1, x2, y2, strokePaint)
                canvas.drawCircle(x1, y1, radiusPx * 0.65f, fillPaint)
                canvas.drawCircle(x2, y2, radiusPx, fillPaint)
                canvas.drawCircle(x2, y2, radiusPx, strokePaint)
                canvas.drawCircle(x2, y2, radiusPx * 0.2f, dotPaint)
            } else {
                canvas.drawCircle(x1, y1, radiusPx, fillPaint)
                canvas.drawCircle(x1, y1, radiusPx, strokePaint)
                canvas.drawCircle(x1, y1, radiusPx * 0.22f, dotPaint)
            }
        }
    }

    companion object {
        const val TAP_INDICATOR_DURATION_MS = 500L
        const val FIND_IMAGE_INDICATOR_MS = 500L
    }
}
