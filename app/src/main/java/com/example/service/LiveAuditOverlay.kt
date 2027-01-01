package com.example.service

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
import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Barra flotante arrastrable en vivo con botón rojo "DETENER" y círculo rojo semitransparente
 * indicador de toque (FLAG_NOT_TOUCHABLE) mostrado antes de cada dispatchGesture.
 */
class LiveAuditOverlay(
    private val context: Context,
    private val onEmergencyStop: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var barView: View? = null
    private var barParams: WindowManager.LayoutParams? = null
    private var statusTextView: TextView? = null
    private var indicatorView: View? = null

    private fun overlayWindowType(): Int {
        return if (Settings.canDrawOverlays(context)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showOrUpdateBar(actionLabel: String) {
        mainHandler.post {
            val wm = windowManager ?: return@post
            if (barView != null) {
                statusTextView?.text = actionLabel
                return@post
            }

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val padH = dp(10f).toInt()
                val padV = dp(7f).toInt()
                setPadding(padH, padV, padH, padV)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#EE0F172A"))
                    cornerRadius = dp(14f)
                    setStroke(dp(1.5f).toInt(), Color.parseColor("#EF4444"))
                }
            }

            val dragHandle = TextView(context).apply {
                text = "⋮⋮"
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(dp(2f).toInt(), 0, dp(8f).toInt(), 0)
            }
            root.addView(dragHandle)

            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#EF4444"))
                }
            }
            root.addView(
                dot,
                LinearLayout.LayoutParams(dp(9f).toInt(), dp(9f).toInt()).apply {
                    marginEnd = dp(8f).toInt()
                },
            )

            val tv = TextView(context).apply {
                text = actionLabel
                setTextColor(Color.parseColor("#F8FAFC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8f).toInt()
                }
            }
            statusTextView = tv
            root.addView(tv)

            val stopBtn = Button(context).apply {
                text = "DETENER"
                isAllCaps = false
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(12f).toInt(), dp(4f).toInt(), dp(12f).toInt(), dp(4f).toInt())
                minHeight = dp(36f).toInt()
                minimumHeight = dp(36f).toInt()
                minWidth = 0
                minimumWidth = 0
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#DC2626"))
                    cornerRadius = dp(10f)
                }
                setOnClickListener {
                    dismissInternal()
                    onEmergencyStop()
                }
            }
            root.addView(stopBtn)

            val wrapper = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val margin = dp(10f).toInt()
                setPadding(margin, 0, margin, 0)
                addView(
                    root,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

            val (screenW, _) = getScreenSize()
            val params = WindowManager.LayoutParams(
                (screenW * 0.94f).roundToInt().coerceAtLeast(dp(240f).toInt()),
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = ((screenW - width) / 2).coerceAtLeast(0)
                y = dp(34f).toInt()
            }

            val dragListener = object : View.OnTouchListener {
                private var startX = 0
                private var startY = 0
                private var touchRawX = 0f
                private var touchRawY = 0f

                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    val p = barParams ?: return false
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            startX = p.x
                            startY = p.y
                            touchRawX = event.rawX
                            touchRawY = event.rawY
                            return true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val (sw, sh) = getScreenSize()
                            val dx = (event.rawX - touchRawX).roundToInt()
                            val dy = (event.rawY - touchRawY).roundToInt()
                            p.x = (startX + dx).coerceIn(0, (sw - wrapper.width).coerceAtLeast(0))
                            p.y = (startY + dy).coerceIn(0, (sh - wrapper.height).coerceAtLeast(0))
                            runCatching { wm.updateViewLayout(wrapper, p) }
                            return true
                        }
                        else -> return false
                    }
                }
            }
            dragHandle.setOnTouchListener(dragListener)
            tv.setOnTouchListener(dragListener)
            root.setOnTouchListener(dragListener)

            runCatching {
                wm.addView(wrapper, params)
                barView = wrapper
                barParams = params
            }.onFailure { err ->
                CycleStateHolder.appendLog("No se pudo mostrar barra flotante: ${err.localizedMessage}")
            }
        }
    }

    /**
     * Dibuja un círculo rojo semitransparente (FLAG_NOT_TOUCHABLE) en (x,y) durante 600ms antes de tocar.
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
        removeIndicatorInternal()
        val wm = windowManager
        barView?.let { v -> runCatching { wm?.removeView(v) } }
        barView = null
        barParams = null
        statusTextView = null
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
            color = Color.argb(115, 239, 68, 68)
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(240, 239, 68, 68)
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
        const val TAP_INDICATOR_DURATION_MS = 600L
        const val FIND_IMAGE_INDICATOR_MS = 500L
    }
}
