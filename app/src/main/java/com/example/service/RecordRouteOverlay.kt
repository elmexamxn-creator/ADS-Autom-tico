package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.data.AdMemoryManager
import com.example.data.LocalRouteStep
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Barra flotante arrastrable (TYPE_ACCESSIBILITY_OVERLAY) para grabar scripts visuales:
 * - "Buscar Imagen": captura pantalla, permite dibujar/ajustar un recuadro sobre el botón exacto
 *   y guarda la miniatura PNG + sus coordenadas centrales.
 * - "Toque / Swipe": activa o pausa la captura de toques y deslizamientos.
 * - "Atrás (BACK)": registra y ejecuta GLOBAL_ACTION_BACK.
 * - "Finalizar y Guardar": guarda la lista de pasos en ads_memory.json.
 */
class RecordRouteOverlay(
    private val context: Context,
    private val onForwardTap: (normX: Int, normY: Int, onDone: () -> Unit) -> Unit,
    private val onForwardSwipe: (x1: Int, y1: Int, x2: Int, y2: Int, onDone: () -> Unit) -> Unit,
    private val onForwardBack: () -> Unit,
    private val onCaptureScreenshot: (onResult: (Bitmap?) -> Unit) -> Unit,
    private val onSaveTemplate: (packageName: String, cropped: Bitmap) -> String,
    private val onSaved: (packageName: String, gameName: String, steps: List<LocalRouteStep>, adButtonCoords: String) -> Unit,
    private val onCancelled: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var captureView: View? = null
    private var captureParams: WindowManager.LayoutParams? = null
    private var barView: View? = null
    private var barParams: WindowManager.LayoutParams? = null
    private var cropOverlayView: View? = null
    private var statusText: TextView? = null
    private var countText: TextView? = null
    private var gestureToggleButton: Button? = null
    private var markAdButton: Button? = null

    private var activePackage: String = ""
    private var activeGameName: String = ""
    private val recordedSteps = ArrayList<LocalRouteStep>()
    private var markedAdCoords: String = ""
    private var gestureCaptureActive: Boolean = false
    private var markAdButtonMode: Boolean = false
    private var lastActionTimeMs: Long = 0L
    private var forwardingGesture: Boolean = false
    private var activeCropBitmap: Bitmap? = null

    val isShowing: Boolean
        get() = barView != null || cropOverlayView != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(packageName: String, gameName: String) {
        mainHandler.post {
            dismissInternal()

            activePackage = packageName
            activeGameName = gameName.ifBlank { packageName.substringAfterLast('.') }
            recordedSteps.clear()
            markedAdCoords = ""
            gestureCaptureActive = false
            markAdButtonMode = false
            lastActionTimeMs = System.currentTimeMillis()
            forwardingGesture = false

            val wm = windowManager ?: return@post

            // 1. Capa transparente de captura de gestos (arranca pasiva para no bloquear el juego mientras arrastras)
            val touchLayer = View(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                var downRawX = 0f
                var downRawY = 0f
                val swipeThresholdPx = dp(36f)

                setOnTouchListener { _, event ->
                    if (forwardingGesture || (!gestureCaptureActive && !markAdButtonMode)) {
                        return@setOnTouchListener false
                    }
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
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

                            if (markAdButtonMode) {
                                markedAdCoords = "($nX1,$nY1)"
                                markAdButtonMode = false
                                markAdButton?.text = "Btn OK"
                                updateCaptureLayerTouchability()
                                updateLabels("Botón Ver anuncio fijado: $markedAdCoords")
                                forwardWithPassThrough { done ->
                                    onForwardTap(nX1, nY1, done)
                                }
                            } else if (dist >= swipeThresholdPx) {
                                appendWaitIfNeeded()
                                recordedSteps.add(
                                    LocalRouteStep(
                                        action = "swipe",
                                        x = nX1,
                                        y = nY1,
                                        x2 = nX2,
                                        y2 = nY2,
                                        delayMs = 1_200L,
                                        label = "Swipe ($nX1,$nY1→$nX2,$nY2)",
                                    )
                                )
                                updateLabels("Swipe ($nX1,$nY1)->($nX2,$nY2)")
                                forwardWithPassThrough { done ->
                                    onForwardSwipe(nX1, nY1, nX2, nY2, done)
                                }
                            } else {
                                appendWaitIfNeeded()
                                recordedSteps.add(
                                    LocalRouteStep(
                                        action = "tap",
                                        x = nX1,
                                        y = nY1,
                                        delayMs = 1_500L,
                                        label = "Toque ($nX1,$nY1)",
                                    )
                                )
                                updateLabels("Toque ($nX1,$nY1)")
                                forwardWithPassThrough { done ->
                                    onForwardTap(nX1, nY1, done)
                                }
                            }
                            lastActionTimeMs = System.currentTimeMillis()
                            true
                        }

                        else -> false
                    }
                }
            }

            val capParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }

            // 2. Barra flotante arrastrable
            val (screenW, _) = getScreenSize()
            val barWidth = (screenW * 0.94f).roundToInt().coerceAtLeast(dp(260f).toInt())
            val bParams = WindowManager.LayoutParams(
                barWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = ((screenW - barWidth) / 2).coerceAtLeast(0)
                y = dp(32f).toInt()
            }

            val barLayout = buildDraggableControlBar(wm, bParams)

            runCatching {
                wm.addView(touchLayer, capParams)
                captureView = touchLayer
                captureParams = capParams
                wm.addView(barLayout, bParams)
                barView = barLayout
                barParams = bParams
                CycleStateHolder.setRecordingState(true, activePackage, 0)
            }.onFailure { err ->
                CycleStateHolder.appendLog("No se pudo abrir overlay grabador: ${err.localizedMessage}")
                dismissInternal()
            }
        }
    }

    fun dismiss() {
        mainHandler.post { dismissInternal() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildDraggableControlBar(
        wm: WindowManager,
        params: WindowManager.LayoutParams,
    ): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(10f).toInt()
            val padV = dp(8f).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00F172A"))
                cornerRadius = dp(16f)
                setStroke(dp(1.5f).toInt(), Color.parseColor("#38BDF8"))
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dragHandle = TextView(context).apply {
            text = "⋮⋮"
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(2f).toInt(), 0, dp(6f).toInt(), 0)
        }

        val titleView = TextView(context).apply {
            text = "Grabando: $activeGameName"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
        }

        val counterView = TextView(context).apply {
            text = "Pasos: 0"
            setTextColor(Color.parseColor("#10B981"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(6f).toInt(), 0, dp(6f).toInt(), 0)
        }
        countText = counterView

        val closeBtn = createMiniButton("×", "#450A0A", "#FCA5A5") {
            dismissInternal()
            onCancelled()
        }

        headerRow.addView(dragHandle)
        headerRow.addView(titleView)
        headerRow.addView(counterView)
        headerRow.addView(closeBtn, LinearLayout.LayoutParams(dp(34f).toInt(), dp(30f).toInt()))

        val hintView = TextView(context).apply {
            text = "Arrastra la barra desde aquí. Usa \"Buscar Imagen\" o activa \"Toque / Swipe\"."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(0, dp(2f).toInt(), 0, dp(6f).toInt())
            maxLines = 2
        }
        statusText = hintView

        // Fila 1: Buscar Imagen | Toque / Swipe | Atrás (BACK)
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4f).toInt())
        }

        val findImageBtn = createMiniButton("Buscar Imagen", "#065F46", "#6EE7B7") {
            startCropCaptureFlow()
        }

        val gestureBtn = createMiniButton("Toque / Swipe", "#1E293B", "#E2E8F0") {
            markAdButtonMode = false
            gestureCaptureActive = !gestureCaptureActive
            updateCaptureLayerTouchability()
            if (gestureCaptureActive) {
                gestureToggleButton?.text = "Capturando…"
                gestureToggleButton?.background = roundedBg("#0C4A6E", "#38BDF8")
                updateLabels("Toca o desliza en el juego para grabar")
            } else {
                gestureToggleButton?.text = "Toque / Swipe"
                gestureToggleButton?.background = roundedBg("#1E293B", null)
                updateLabels("Captura en pausa (puedes navegar libre)")
            }
        }
        gestureToggleButton = gestureBtn

        val backBtn = createMiniButton("Atrás (BACK)", "#1E293B", "#E2E8F0") {
            appendWaitIfNeeded()
            recordedSteps.add(LocalRouteStep(action = "back", delayMs = 1_500L, label = "Atrás (BACK)"))
            lastActionTimeMs = System.currentTimeMillis()
            updateLabels("BACK registrado")
            onForwardBack()
        }

        row1.addView(findImageBtn, weightedBtnParams(1.25f))
        row1.addView(gestureBtn, weightedBtnParams(1.15f))
        row1.addView(backBtn, weightedBtnParams(1.0f, marginEndPx = 0))

        // Fila 2: +5s | Btn Anuncio | Finalizar y Guardar
        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val waitBtn = createMiniButton("+5s", "#1E293B", "#CBD5E1") {
            recordedSteps.add(LocalRouteStep(action = "wait", delayMs = 5_000L, label = "Esperar 5s"))
            lastActionTimeMs = System.currentTimeMillis()
            updateLabels("Espera 5s añadida")
        }

        val adBtn = createMiniButton("Btn Anuncio", "#0F3A4D", "#38BDF8") {
            gestureCaptureActive = false
            gestureToggleButton?.text = "Toque / Swipe"
            gestureToggleButton?.background = roundedBg("#1E293B", null)
            markAdButtonMode = !markAdButtonMode
            updateCaptureLayerTouchability()
            if (markAdButtonMode) {
                markAdButton?.text = "Toca btn…"
                updateLabels("Toca ahora el botón \"Ver anuncio\" en pantalla")
            } else {
                markAdButton?.text = if (markedAdCoords.isNotEmpty()) "Btn OK" else "Btn Anuncio"
                updateLabels("Modo anuncio cancelado")
            }
        }
        markAdButton = adBtn

        val saveBtn = createMiniButton("Finalizar y Guardar", "#1D4ED8", "#FFFFFF") {
            val stepsCopy = recordedSteps.toList()
            val pkg = activePackage
            val name = activeGameName
            val adCoords = markedAdCoords
            dismissInternal()
            onSaved(pkg, name, stepsCopy, adCoords)
        }

        row2.addView(waitBtn, weightedBtnParams(0.55f))
        row2.addView(adBtn, weightedBtnParams(0.95f))
        row2.addView(saveBtn, weightedBtnParams(1.5f, marginEndPx = 0))

        container.addView(headerRow)
        container.addView(hintView)
        container.addView(row1)
        container.addView(row2)

        // Hacer toda la cabecera y el contenedor arrastrables con el dedo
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
                        p.x = (startX + dx).coerceIn(0, (sw - container.width).coerceAtLeast(0))
                        p.y = (startY + dy).coerceIn(0, (sh - container.height).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(container, p) }
                        return true
                    }
                    else -> return false
                }
            }
        }
        dragHandle.setOnTouchListener(dragListener)
        titleView.setOnTouchListener(dragListener)
        counterView.setOnTouchListener(dragListener)
        hintView.setOnTouchListener(dragListener)
        container.setOnTouchListener(dragListener)

        return container
    }

    private fun startCropCaptureFlow() {
        val bar = barView
        val cap = captureView
        bar?.visibility = View.INVISIBLE
        cap?.visibility = View.INVISIBLE
        gestureCaptureActive = false
        markAdButtonMode = false
        gestureToggleButton?.text = "Toque / Swipe"
        gestureToggleButton?.background = roundedBg("#1E293B", null)
        updateCaptureLayerTouchability()

        mainHandler.postDelayed({
            onCaptureScreenshot { bitmap ->
                mainHandler.post {
                    if (bitmap == null || bitmap.isRecycled) {
                        bar?.visibility = View.VISIBLE
                        cap?.visibility = View.VISIBLE
                        updateLabels("No se pudo capturar pantalla para recortar.")
                        return@post
                    }
                    showCropOverlay(bitmap)
                }
            }
        }, 280L)
    }

    private fun showCropOverlay(screenshot: Bitmap) {
        val wm = windowManager ?: run {
            screenshot.recycle()
            barView?.visibility = View.VISIBLE
            captureView?.visibility = View.VISIBLE
            return
        }
        removeCropOverlayInternal()
        activeCropBitmap = screenshot

        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
        }

        val cropView = CropSelectionView(context, screenshot)
        root.addView(
            cropView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(12f).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F20F172A"))
                cornerRadius = dp(16f)
                setStroke(dp(1.5f).toInt(), Color.parseColor("#10B981"))
            }
        }

        val title = TextView(context).apply {
            text = "Ajusta el recuadro sobre el botón exacto"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        val subtitle = TextView(context).apply {
            text = "Arrastra el centro para mover o las esquinas para redimensionar."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2f).toInt(), 0, dp(8f).toInt())
        }

        val labelInput = EditText(context).apply {
            hint = "Nombre (ej. Botón + verde, X roja)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 1
            val pH = dp(10f).toInt()
            val pV = dp(8f).toInt()
            setPadding(pH, pV, pH, pV)
            background = roundedBg("#1E293B", "#334155")
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8f).toInt(), 0, 0)
        }

        val cancelBtn = createMiniButton("Cancelar", "#450A0A", "#FCA5A5") {
            removeCropOverlayInternal()
            barView?.visibility = View.VISIBLE
            captureView?.visibility = View.VISIBLE
            updateLabels("Recorte cancelado")
        }

        val confirmBtn = createMiniButton("Guardar recorte", "#065F46", "#6EE7B7") {
            val cropRect = cropView.getSelectedBitmapRect()
            if (cropRect == null || cropRect.width() < 8 || cropRect.height() < 8) {
                subtitle.text = "Recuadro demasiado pequeño. Ajusta las esquinas."
                subtitle.setTextColor(Color.parseColor("#FCA5A5"))
                return@createMiniButton
            }
            val cropped = runCatching {
                Bitmap.createBitmap(
                    screenshot,
                    cropRect.left,
                    cropRect.top,
                    cropRect.width(),
                    cropRect.height(),
                )
            }.getOrNull()

            if (cropped == null) {
                subtitle.text = "No se pudo recortar esa región."
                return@createMiniButton
            }

            val savedPath = onSaveTemplate(activePackage, cropped)
            cropped.recycle()
            if (savedPath.isBlank()) {
                subtitle.text = "Error guardando la miniatura PNG."
                return@createMiniButton
            }

            val centerX = (((cropRect.left + cropRect.right) / 2f) / screenshot.width.toFloat() * 1000f)
                .roundToInt().coerceIn(0, 1000)
            val centerY = (((cropRect.top + cropRect.bottom) / 2f) / screenshot.height.toFloat() * 1000f)
                .roundToInt().coerceIn(0, 1000)
            val friendlyLabel = labelInput.text?.toString()?.trim().orEmpty()
                .ifBlank { "Botón #${recordedSteps.count { it.action == "find_image" } + 1}" }

            recordedSteps.add(
                LocalRouteStep(
                    action = "find_image",
                    x = centerX,
                    y = centerY,
                    delayMs = 1_500L,
                    label = friendlyLabel,
                    imagePath = savedPath,
                    similarityPercent = LocalRouteStep.DEFAULT_SIMILARITY_PERCENT,
                    optionalSkip = false,
                )
            )
            lastActionTimeMs = System.currentTimeMillis()
            removeCropOverlayInternal()
            barView?.visibility = View.VISIBLE
            captureView?.visibility = View.VISIBLE
            updateLabels("Imagen guardada: $friendlyLabel ($centerX,$centerY)")
        }

        btnRow.addView(cancelBtn, weightedBtnParams(1f))
        btnRow.addView(confirmBtn, weightedBtnParams(1.4f, marginEndPx = 0))

        controls.addView(title)
        controls.addView(subtitle)
        controls.addView(labelInput)
        controls.addView(btnRow)

        val controlParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.BOTTOM
            val m = dp(12f).toInt()
            setMargins(m, m, m, dp(28f).toInt())
        }
        root.addView(controls, controlParams)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        runCatching {
            wm.addView(root, params)
            cropOverlayView = root
        }.onFailure { err ->
            removeCropOverlayInternal()
            barView?.visibility = View.VISIBLE
            captureView?.visibility = View.VISIBLE
            updateLabels("Error abriendo recortador: ${err.localizedMessage}")
        }
    }

    private fun updateCaptureLayerTouchability() {
        val layer = captureView ?: return
        val params = captureParams ?: return
        val wm = windowManager ?: return
        val shouldCapture = !forwardingGesture && (gestureCaptureActive || markAdButtonMode)
        params.flags = if (shouldCapture) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        runCatching { wm.updateViewLayout(layer, params) }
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
        setPadding(dp(6f).toInt(), dp(2f).toInt(), dp(6f).toInt(), dp(2f).toInt())
        minHeight = dp(38f).toInt()
        minimumHeight = dp(38f).toInt()
        minWidth = 0
        minimumWidth = 0
        background = roundedBg(bgHex, null)
        setOnClickListener { onClick() }
    }

    private fun roundedBg(bgHex: String, strokeHex: String?): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(bgHex))
        cornerRadius = dp(10f)
        if (strokeHex != null) {
            setStroke(dp(1f).toInt(), Color.parseColor(strokeHex))
        }
    }

    private fun weightedBtnParams(weight: Float, marginEndPx: Int = dp(4f).toInt()): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
            marginEnd = marginEndPx
        }
    }

    private fun appendWaitIfNeeded() {
        val elapsedMs = System.currentTimeMillis() - lastActionTimeMs
        if (elapsedMs >= 2_000L && recordedSteps.isNotEmpty()) {
            val rounded = ((elapsedMs / 500L) * 500L).coerceIn(1_000L, AdMemoryManager.MAX_STEP_DELAY_MS)
            recordedSteps.add(LocalRouteStep(action = "wait", delayMs = rounded, label = "Esperar ${rounded / 1000.0}s"))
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
            forwardingGesture = false
            updateCaptureLayerTouchability()
        }

        mainHandler.postDelayed(restore, 900L)
        action {
            mainHandler.post {
                mainHandler.removeCallbacks(restore)
                restore.run()
            }
        }
    }

    private fun removeCropOverlayInternal() {
        val wm = windowManager
        cropOverlayView?.let { v -> runCatching { wm?.removeView(v) } }
        cropOverlayView = null
        activeCropBitmap?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        activeCropBitmap = null
    }

    private fun dismissInternal() {
        removeCropOverlayInternal()
        val wm = windowManager
        captureView?.let { v -> runCatching { wm?.removeView(v) } }
        barView?.let { v -> runCatching { wm?.removeView(v) } }
        captureView = null
        captureParams = null
        barView = null
        barParams = null
        statusText = null
        countText = null
        gestureToggleButton = null
        markAdButton = null
        gestureCaptureActive = false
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

    /**
     * Vista de recorte interactiva sobre captura de pantalla completa:
     * - Arrastrar cualquier esquina redimensiona el recuadro.
     * - Arrastrar dentro del recuadro lo mueve.
     * - Arrastrar fuera inicia un nuevo recuadro.
     */
    private class CropSelectionView(
        context: Context,
        private val bitmap: Bitmap,
    ) : View(context) {

        private val destRect = RectF()
        private val selectionRect = RectF()
        private var initialized = false

        private val dimPaint = Paint().apply {
            color = Color.argb(150, 0, 0, 0)
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#10B981")
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38BDF8")
            style = Paint.Style.FILL
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val centerCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 239, 68, 68)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        private enum class DragMode { NONE, MOVE, TL, TR, BL, BR, DRAW_NEW }

        private var dragMode = DragMode.NONE
        private var lastX = 0f
        private var lastY = 0f
        private var drawStartX = 0f
        private var drawStartY = 0f
        private val minBoxPx = 44f
        private val handleHitRadius = 56f

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val scale = min(w.toFloat() / bitmap.width.toFloat(), h.toFloat() / bitmap.height.toFloat())
            val drawW = bitmap.width * scale
            val drawH = bitmap.height * scale
            val left = (w - drawW) / 2f
            val top = (h - drawH) / 2f
            destRect.set(left, top, left + drawW, top + drawH)

            if (!initialized) {
                val boxSize = min(drawW, drawH) * 0.22f
                val cx = destRect.centerX()
                val cy = destRect.centerY()
                selectionRect.set(cx - boxSize / 2f, cy - boxSize / 2f, cx + boxSize / 2f, cy + boxSize / 2f)
                initialized = true
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawBitmap(bitmap, null, destRect, null)

            // Oscurecer fuera del recuadro seleccionado
            canvas.drawRect(destRect.left, destRect.top, destRect.right, selectionRect.top, dimPaint)
            canvas.drawRect(destRect.left, selectionRect.bottom, destRect.right, destRect.bottom, dimPaint)
            canvas.drawRect(destRect.left, selectionRect.top, selectionRect.left, selectionRect.bottom, dimPaint)
            canvas.drawRect(selectionRect.right, selectionRect.top, destRect.right, selectionRect.bottom, dimPaint)

            // Borde y mira central
            canvas.drawRect(selectionRect, borderPaint)
            val cx = selectionRect.centerX()
            val cy = selectionRect.centerY()
            canvas.drawLine(cx - 12f, cy, cx + 12f, cy, centerCrossPaint)
            canvas.drawLine(cx, cy - 12f, cx, cy + 12f, centerCrossPaint)

            // Esquinas arrastrables
            val r = 13f
            listOf(
                selectionRect.left to selectionRect.top,
                selectionRect.right to selectionRect.top,
                selectionRect.left to selectionRect.bottom,
                selectionRect.right to selectionRect.bottom,
            ).forEach { (hx, hy) ->
                canvas.drawCircle(hx, hy, r, handlePaint)
                canvas.drawCircle(hx, hy, r, handleStroke)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x.coerceIn(destRect.left, destRect.right)
            val y = event.y.coerceIn(destRect.top, destRect.bottom)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragMode = when {
                        near(x, y, selectionRect.left, selectionRect.top) -> DragMode.TL
                        near(x, y, selectionRect.right, selectionRect.top) -> DragMode.TR
                        near(x, y, selectionRect.left, selectionRect.bottom) -> DragMode.BL
                        near(x, y, selectionRect.right, selectionRect.bottom) -> DragMode.BR
                        selectionRect.contains(x, y) -> DragMode.MOVE
                        else -> DragMode.DRAW_NEW
                    }
                    lastX = x
                    lastY = y
                    drawStartX = x
                    drawStartY = y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = x - lastX
                    val dy = y - lastY
                    when (dragMode) {
                        DragMode.MOVE -> {
                            val w = selectionRect.width()
                            val h = selectionRect.height()
                            val newLeft = (selectionRect.left + dx).coerceIn(destRect.left, destRect.right - w)
                            val newTop = (selectionRect.top + dy).coerceIn(destRect.top, destRect.bottom - h)
                            selectionRect.set(newLeft, newTop, newLeft + w, newTop + h)
                        }
                        DragMode.TL -> {
                            selectionRect.left = x.coerceIn(destRect.left, selectionRect.right - minBoxPx)
                            selectionRect.top = y.coerceIn(destRect.top, selectionRect.bottom - minBoxPx)
                        }
                        DragMode.TR -> {
                            selectionRect.right = x.coerceIn(selectionRect.left + minBoxPx, destRect.right)
                            selectionRect.top = y.coerceIn(destRect.top, selectionRect.bottom - minBoxPx)
                        }
                        DragMode.BL -> {
                            selectionRect.left = x.coerceIn(destRect.left, selectionRect.right - minBoxPx)
                            selectionRect.bottom = y.coerceIn(selectionRect.top + minBoxPx, destRect.bottom)
                        }
                        DragMode.BR -> {
                            selectionRect.right = x.coerceIn(selectionRect.left + minBoxPx, destRect.right)
                            selectionRect.bottom = y.coerceIn(selectionRect.top + minBoxPx, destRect.bottom)
                        }
                        DragMode.DRAW_NEW -> {
                            val left = min(drawStartX, x)
                            val right = max(drawStartX, x)
                            val top = min(drawStartY, y)
                            val bottom = max(drawStartY, y)
                            if (abs(right - left) >= minBoxPx * 0.5f && abs(bottom - top) >= minBoxPx * 0.5f) {
                                selectionRect.set(left, top, right, bottom)
                            }
                        }
                        DragMode.NONE -> Unit
                    }
                    lastX = x
                    lastY = y
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragMode = DragMode.NONE
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        fun getSelectedBitmapRect(): Rect? {
            if (destRect.width() <= 1f || destRect.height() <= 1f) return null
            val leftNorm = ((selectionRect.left - destRect.left) / destRect.width()).coerceIn(0f, 1f)
            val topNorm = ((selectionRect.top - destRect.top) / destRect.height()).coerceIn(0f, 1f)
            val rightNorm = ((selectionRect.right - destRect.left) / destRect.width()).coerceIn(0f, 1f)
            val bottomNorm = ((selectionRect.bottom - destRect.top) / destRect.height()).coerceIn(0f, 1f)

            val l = (leftNorm * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
            val t = (topNorm * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
            val r = (rightNorm * bitmap.width).roundToInt().coerceIn(l + 1, bitmap.width)
            val b = (bottomNorm * bitmap.height).roundToInt().coerceIn(t + 1, bitmap.height)
            return Rect(l, t, r, b)
        }

        private fun near(x: Float, y: Float, tx: Float, ty: Float): Boolean {
            return hypot((x - tx).toDouble(), (y - ty).toDouble()) <= handleHitRadius
        }
    }
}
