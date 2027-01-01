package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.example.data.AdMemoryManager
import com.example.data.LocalRouteStep
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Overlay flotante superior (TYPE_ACCESSIBILITY_OVERLAY) para grabar paso a paso
 * la ruta fija del usuario y las coordenadas exactas del botón "Ver anuncio".
 */
class RecordRouteOverlay(
    private val context: Context,
    private val onForwardTap: (normX: Int, normY: Int, onDone: () -> Unit) -> Unit,
    private val onForwardSwipe: (x1: Int, y1: Int, x2: Int, y2: Int, onDone: () -> Unit) -> Unit,
    private val onForwardBack: () -> Unit,
    private val onSaved: (packageName: String, gameName: String, steps: List<LocalRouteStep>, adButtonCoords: String) -> Unit,
    private val onCancelled: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var captureView: View? = null
    private var captureParams: WindowManager.LayoutParams? = null
    private var barView: View? = null
    private var statusText: TextView? = null
    private var countText: TextView? = null
    private var markAdButton: Button? = null

    private var activePackage: String = ""
    private var activeGameName: String = ""
    private val recordedSteps = ArrayList<LocalRouteStep>()
    private var markedAdCoords: String = ""
    private var markAdButtonMode: Boolean = false
    private var lastActionTimeMs: Long = 0L
    private var forwardingGesture: Boolean = false

    val isShowing: Boolean
        get() = barView != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(packageName: String, gameName: String) {
        mainHandler.post {
            dismissInternal()

            activePackage = packageName
            activeGameName = gameName.ifBlank { packageName.substringAfterLast('.') }
            recordedSteps.clear()
            markedAdCoords = ""
            markAdButtonMode = false
            lastActionTimeMs = System.currentTimeMillis()
            forwardingGesture = false

            val wm = windowManager ?: return@post

            // 1. Capa transparente de captura de gestos (debajo de la barra superior)
            val touchLayer = View(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                var downX = 0f
                var downY = 0f
                var downRawX = 0f
                var downRawY = 0f
                val swipeThresholdPx = dp(36f)

                setOnTouchListener { _, event ->
                    if (forwardingGesture) return@setOnTouchListener false
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.x
                            downY = event.y
                            downRawX = event.rawX
                            downRawY = event.rawY
                            true
                        }

                        MotionEvent.ACTION_UP -> {
                            val upRawX = event.rawX
                            val upRawY = event.rawY
                            val dist = hypot((upRawX - downRawX).toDouble(), (upRawY - downRawY).toDouble())
                            val (screenW, screenH) = getScreenSize()
                            val nX1 = ((downRawX / screenW) * 1000f).roundToInt().coerceIn(0, 1000)
                            val nY1 = ((downRawY / screenH) * 1000f).roundToInt().coerceIn(0, 1000)
                            val nX2 = ((upRawX / screenW) * 1000f).roundToInt().coerceIn(0, 1000)
                            val nY2 = ((upRawY / screenH) * 1000f).roundToInt().coerceIn(0, 1000)

                            if (dist >= swipeThresholdPx) {
                                appendWaitIfNeeded()
                                recordedSteps.add(
                                    LocalRouteStep(
                                        action = "swipe",
                                        x = nX1,
                                        y = nY1,
                                        x2 = nX2,
                                        y2 = nY2,
                                        delayMs = 1_200L,
                                    )
                                )
                                updateLabels("Swipe ($nX1,$nY1)->($nX2,$nY2)")
                                forwardWithPassThrough { done ->
                                    onForwardSwipe(nX1, nY1, nX2, nY2, done)
                                }
                            } else if (markAdButtonMode) {
                                markedAdCoords = "($nX1,$nY1)"
                                markAdButtonMode = false
                                markAdButton?.text = "Btn OK"
                                updateLabels("Botón Ver anuncio: $markedAdCoords")
                                forwardWithPassThrough { done ->
                                    onForwardTap(nX1, nY1, done)
                                }
                            } else {
                                appendWaitIfNeeded()
                                recordedSteps.add(
                                    LocalRouteStep(
                                        action = "tap",
                                        x = nX1,
                                        y = nY1,
                                        delayMs = 1_500L,
                                    )
                                )
                                updateLabels("Tap ($nX1,$nY1)")
                                forwardWithPassThrough { done ->
                                    onForwardTap(nX1, nY1, done)
                                }
                            }
                            lastActionTimeMs = System.currentTimeMillis()
                            true
                        }

                        else -> {
                            // Keep unused locals clean
                            downX.let { _ -> downY }
                            false
                        }
                    }
                }
            }

            val capParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }

            // 2. Barra superior compacta de control
            val barLayout = buildTopControlBar()
            val barParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(32f).toInt()
            }

            runCatching {
                wm.addView(touchLayer, capParams)
                captureView = touchLayer
                captureParams = capParams
                wm.addView(barLayout, barParams)
                barView = barLayout
                CycleStateHolder.setRecordingState(true, activePackage, 0)
            }.onFailure { err ->
                CycleStateHolder.appendLog("No se pudo abrir overlay grabador: ${err.localizedMessage}")
                dismissInternal()
            }
        }
    }

    /**
     * Fallback opcional cuando llega TYPE_VIEW_CLICKED sin pasar por el overlay.
     */
    fun recordExternalWaitOrBack(action: String) {
        if (!isShowing) return
        mainHandler.post {
            if (action == "back") {
                appendWaitIfNeeded()
                recordedSteps.add(LocalRouteStep(action = "back", delayMs = 1_500L))
                lastActionTimeMs = System.currentTimeMillis()
                updateLabels("BACK registrado")
            }
        }
    }

    fun dismiss() {
        mainHandler.post { dismissInternal() }
    }

    private fun buildTopControlBar(): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(12f).toInt()
            val padV = dp(8f).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE11182A"))
                cornerRadius = dp(16f)
                setStroke(dp(1.5f).toInt(), Color.parseColor("#38BDF8"))
            }
        }

        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val margin = dp(10f).toInt()
            setPadding(margin, 0, margin, 0)
            addView(
                container,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(context).apply {
            text = "Grabando: $activeGameName"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val counterView = TextView(context).apply {
            text = "Pasos: 0"
            setTextColor(Color.parseColor("#10B981"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        countText = counterView
        headerRow.addView(titleView)
        headerRow.addView(counterView)

        val hintView = TextView(context).apply {
            text = "Toca o desliza sobre el juego. Pulsa Btn Anuncio antes de tocar \"Ver anuncio\"."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2f).toInt(), 0, dp(6f).toInt())
        }
        statusText = hintView

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val waitBtn = createMiniButton("+5s", "#1E293B", "#E2E8F0") {
            recordedSteps.add(LocalRouteStep(action = "wait", delayMs = 5_000L))
            lastActionTimeMs = System.currentTimeMillis()
            updateLabels("WAIT 5s añadido")
        }

        val backBtn = createMiniButton("Atrás", "#1E293B", "#E2E8F0") {
            appendWaitIfNeeded()
            recordedSteps.add(LocalRouteStep(action = "back", delayMs = 1_500L))
            lastActionTimeMs = System.currentTimeMillis()
            updateLabels("BACK registrado")
            onForwardBack()
        }

        val adBtn = createMiniButton("Btn Anuncio", "#0F3A4D", "#38BDF8") {
            markAdButtonMode = !markAdButtonMode
            if (markAdButtonMode) {
                markAdButton?.text = "Toca botón…"
                updateLabels("Toca ahora el botón \"Ver anuncio\" en pantalla")
            } else {
                markAdButton?.text = if (markedAdCoords.isNotEmpty()) "Btn OK" else "Btn Anuncio"
                updateLabels("Modo normal de grabación")
            }
        }
        markAdButton = adBtn

        val saveBtn = createMiniButton("Guardar", "#065F46", "#6EE7B7") {
            val stepsCopy = recordedSteps.toList()
            val pkg = activePackage
            val name = activeGameName
            val adCoords = markedAdCoords
            dismissInternal()
            onSaved(pkg, name, stepsCopy, adCoords)
        }

        val cancelBtn = createMiniButton("Cancelar", "#450A0A", "#FCA5A5") {
            dismissInternal()
            onCancelled()
        }

        btnRow.addView(waitBtn, weightedBtnParams())
        btnRow.addView(backBtn, weightedBtnParams())
        btnRow.addView(adBtn, weightedBtnParams(1.25f))
        btnRow.addView(saveBtn, weightedBtnParams(1.05f))
        btnRow.addView(cancelBtn, weightedBtnParams(1.05f))

        container.addView(headerRow)
        container.addView(hintView)
        container.addView(btnRow)
        return wrapper
    }

    private fun createMiniButton(
        label: String,
        bgHex: String,
        textHex: String,
        onClick: () -> Unit,
    ): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        setTextColor(Color.parseColor(textHex))
        setPadding(dp(4f).toInt(), dp(2f).toInt(), dp(4f).toInt(), dp(2f).toInt())
        minHeight = dp(38f).toInt()
        minimumHeight = dp(38f).toInt()
        minWidth = 0
        minimumWidth = 0
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(10f)
        }
        setOnClickListener { onClick() }
    }

    private fun weightedBtnParams(weight: Float = 0.85f): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
            marginEnd = dp(4f).toInt()
        }
    }

    private fun appendWaitIfNeeded() {
        val elapsedMs = System.currentTimeMillis() - lastActionTimeMs
        if (elapsedMs >= 2_000L) {
            // Redondear a múltiplos de 500ms y limitar a 120s
            val rounded = ((elapsedMs / 500L) * 500L).coerceIn(1_000L, AdMemoryManager.MAX_STEP_DELAY_MS)
            recordedSteps.add(LocalRouteStep(action = "wait", delayMs = rounded))
        }
    }

    private fun updateLabels(detail: String) {
        val adPart = if (markedAdCoords.isNotEmpty()) " • Anuncio:$markedAdCoords" else ""
        countText?.text = "Pasos: ${recordedSteps.size}"
        statusText?.text = "$detail$adPart"
        CycleStateHolder.setRecordingState(true, activePackage, recordedSteps.size)
    }

    private fun forwardWithPassThrough(action: (onDone: () -> Unit) -> Unit) {
        val layer = captureView ?: return
        val params = captureParams ?: return
        val wm = windowManager ?: return
        forwardingGesture = true
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(layer, params) }

        val restore = Runnable {
            if (captureView === layer) {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                runCatching { wm.updateViewLayout(layer, params) }
            }
            forwardingGesture = false
        }

        // Fallback safety timer in case gesture callback doesn't fire
        mainHandler.postDelayed(restore, 900L)
        action {
            mainHandler.post {
                mainHandler.removeCallbacks(restore)
                restore.run()
            }
        }
    }

    private fun dismissInternal() {
        val wm = windowManager
        captureView?.let { v -> runCatching { wm?.removeView(v) } }
        barView?.let { v -> runCatching { wm?.removeView(v) } }
        captureView = null
        captureParams = null
        barView = null
        statusText = null
        countText = null
        markAdButton = null
        markAdButtonMode = false
        forwardingGesture = false
        CycleStateHolder.setRecordingState(false, "", 0)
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
}
