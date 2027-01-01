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
import android.widget.ScrollView
import android.widget.TextView
import com.example.data.AdMemoryManager
import com.example.data.LocalRouteStep
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Barra flotante compacta, arrastrable y minimizable inspirada en Image Clicker:
 * - Minimizar (se colapsa a burbuja circular con borde lima en el borde de la pantalla)
 * - Capturar Imagen (recorte ajustable PNG + coordenadas centrales)
 * - + Acción Manual (Clic único, Deslizar, Retardo, Atrás, Inicio, App reciente)
 * - Ver Lista de Pasos (panel flotante desplegable)
 * - Guardar y Cerrar (más indicador de modo "Btn Anuncio" y cancelación)
 */
class RecordRouteOverlay(
    private val context: Context,
    private val onForwardTap: (normX: Int, normY: Int, onDone: () -> Unit) -> Unit,
    private val onForwardSwipe: (x1: Int, y1: Int, x2: Int, y2: Int, onDone: () -> Unit) -> Unit,
    private val onForwardBack: () -> Unit,
    private val onForwardHome: () -> Unit = {},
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
    private var mainCard: LinearLayout? = null
    private var row1Layout: LinearLayout? = null
    private var row2Layout: LinearLayout? = null
    private var drawerPanel: LinearLayout? = null
    private var cropOverlayView: View? = null
    private var statusText: TextView? = null
    private var countText: TextView? = null
    private var markAdButton: TextView? = null
    private var bubbleView: TextView? = null

    private var activePackage: String = ""
    private var activeGameName: String = ""
    private val recordedSteps = ArrayList<LocalRouteStep>()
    private var markedAdCoords: String = ""
    private var gestureCaptureActive: Boolean = false
    private var markAdButtonMode: Boolean = false
    private var isMinimized: Boolean = false
    private var activeDrawerMode: DrawerMode = DrawerMode.NONE
    private var savedBarX: Int = 0
    private var savedBarY: Int = 0
    private var lastActionTimeMs: Long = 0L
    private var forwardingGesture: Boolean = false
    private var activeCropBitmap: Bitmap? = null

    private enum class DrawerMode { NONE, ADD_MANUAL, STEP_LIST }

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
            isMinimized = false
            activeDrawerMode = DrawerMode.NONE
            lastActionTimeMs = System.currentTimeMillis()
            forwardingGesture = false

            val wm = windowManager ?: return@post

            // 1. Capa transparente de captura de gestos (solo intercepta cuando se activa manualmente)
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
                                updateLabels("Ver anuncio: $markedAdCoords")
                                forwardWithPassThrough { done -> onForwardTap(nX1, nY1, done) }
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
                                gestureCaptureActive = false
                                updateCaptureLayerTouchability()
                                updateLabels("Swipe guardado")
                                forwardWithPassThrough { done -> onForwardSwipe(nX1, nY1, nX2, nY2, done) }
                            } else {
                                appendWaitIfNeeded()
                                recordedSteps.add(
                                    LocalRouteStep(
                                        action = "tap",
                                        x = nX1,
                                        y = nY1,
                                        delayMs = 1_500L,
                                        label = "Clic ($nX1,$nY1)",
                                    )
                                )
                                gestureCaptureActive = false
                                updateCaptureLayerTouchability()
                                updateLabels("Clic ($nX1,$nY1) guardado")
                                forwardWithPassThrough { done -> onForwardTap(nX1, nY1, done) }
                            }
                            lastActionTimeMs = System.currentTimeMillis()
                            refreshDrawerIfOpen()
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

            // 2. Toolbar flotante compacta, arrastrable y minimizable
            val (screenW, screenH) = getScreenSize()
            val bParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (screenW * 0.08f).roundToInt().coerceAtLeast(10)
                y = (screenH * 0.07f).roundToInt().coerceAtLeast(dp(32f).toInt())
            }
            savedBarX = bParams.x
            savedBarY = bParams.y

            val root = buildCompactRecorderBar(wm, bParams)

            runCatching {
                wm.addView(touchLayer, capParams)
                captureView = touchLayer
                captureParams = capParams
                wm.addView(root, bParams)
                barView = root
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
    private fun buildCompactRecorderBar(
        wm: WindowManager,
        params: WindowManager.LayoutParams,
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pH = dp(8f).toInt()
            val pV = dp(7f).toInt()
            setPadding(pH, pV, pH, pV)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00F172A"))
                cornerRadius = dp(20f)
                setStroke(dp(1.2f).toInt(), Color.parseColor("#2C3E5B"))
            }
        }
        mainCard = card

        // --- Fila 1: Burbuja Minimizar | Capturar Imagen | + Acción | Lista | Guardar | × ---
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row1Layout = row1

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
        bubbleView = bubble

        val captureBtn = createIconPill("◉", "#1B283E", "#FF5C5C") {
            startCropCaptureFlow()
        }
        val addManualBtn = createIconPill("+", "#1B283E", "#D2F52C") {
            toggleDrawer(DrawerMode.ADD_MANUAL)
        }
        val listBtn = createIconPill("≡", "#1B283E", "#F1F5F9") {
            toggleDrawer(DrawerMode.STEP_LIST)
        }
        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#2C3E5B"))
        }
        val saveBtn = createIconPill("✓", "#2A3608", "#D2F52C") {
            val stepsCopy = recordedSteps.toList()
            val pkg = activePackage
            val name = activeGameName
            val adCoords = markedAdCoords
            dismissInternal()
            onSaved(pkg, name, stepsCopy, adCoords)
        }
        val closeBtn = createIconPill("×", "#1B283E", "#94A3B8") {
            dismissInternal()
            onCancelled()
        }

        val iconLp = { marginStartDp: Float ->
            LinearLayout.LayoutParams(dp(42f).toInt(), dp(34f).toInt()).apply {
                marginStart = dp(marginStartDp).toInt()
            }
        }

        row1.addView(bubble, LinearLayout.LayoutParams(dp(38f).toInt(), dp(38f).toInt()))
        row1.addView(captureBtn, iconLp(6f))
        row1.addView(addManualBtn, iconLp(5f))
        row1.addView(listBtn, iconLp(5f))
        row1.addView(
            divider,
            LinearLayout.LayoutParams(dp(1f).toInt(), dp(20f).toInt()).apply {
                marginStart = dp(7f).toInt()
                marginEnd = dp(2f).toInt()
            },
        )
        row1.addView(saveBtn, iconLp(5f))
        row1.addView(closeBtn, LinearLayout.LayoutParams(dp(34f).toInt(), dp(34f).toInt()).apply {
            marginStart = dp(4f).toInt()
        })

        // --- Fila 2: Estado compacto estilo Image Clicker (nombre + pasos + Btn Anuncio) ---
        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f).toInt(), dp(6f).toInt(), dp(2f).toInt(), 0)
        }
        row2Layout = row2

        val namePill = TextView(context).apply {
            text = activeGameName.take(14)
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(10f).toInt(), dp(4f).toInt(), dp(10f).toInt(), dp(4f).toInt())
            background = roundedBg("#1B283E", null, radiusDp = 999f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f).toInt()
            }
            maxLines = 1
        }
        statusText = namePill

        val counterBadge = TextView(context).apply {
            text = "0 pasos"
            setTextColor(Color.parseColor("#D2F52C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(dp(8f).toInt(), dp(4f).toInt(), dp(8f).toInt(), dp(4f).toInt())
            background = roundedBg("#2A3608", null, radiusDp = 999f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(6f).toInt()
            }
        }
        countText = counterBadge

        val adChip = TextView(context).apply {
            text = "Btn Anuncio"
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(dp(8f).toInt(), dp(4f).toInt(), dp(8f).toInt(), dp(4f).toInt())
            background = roundedBg("#0F3D52", "#38BDF8", radiusDp = 999f)
            setOnClickListener {
                gestureCaptureActive = false
                markAdButtonMode = !markAdButtonMode
                updateCaptureLayerTouchability()
                text = if (markAdButtonMode) "Toca btn…" else if (markedAdCoords.isNotEmpty()) "Btn OK" else "Btn Anuncio"
                updateLabels(if (markAdButtonMode) "Toca Ver anuncio" else activeGameName.take(14))
            }
        }
        markAdButton = adChip

        row2.addView(namePill)
        row2.addView(counterBadge)
        row2.addView(adChip)

        // --- Cajón desplegable para "+ Acción Manual" o "Ver Lista de Pasos" ---
        val drawer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8f).toInt(), 0, 0)
        }
        drawerPanel = drawer

        card.addView(row1)
        card.addView(row2)
        card.addView(drawer)

        val dragBar = makeDragListener(wm, card, params, onTap = null)
        card.setOnTouchListener(dragBar)
        row2.setOnTouchListener(dragBar)
        namePill.setOnTouchListener(dragBar)

        val bubbleDrag = makeDragListener(wm, card, params) {
            toggleMinimize(wm, card, params)
        }
        bubble.setOnTouchListener(bubbleDrag)

        return card
    }

    private fun toggleMinimize(
        wm: WindowManager,
        card: LinearLayout,
        params: WindowManager.LayoutParams,
    ) {
        val (sw, sh) = getScreenSize()
        isMinimized = !isMinimized
        if (isMinimized) {
            savedBarX = params.x
            savedBarY = params.y
            activeDrawerMode = DrawerMode.NONE
            drawerPanel?.visibility = View.GONE
            row2Layout?.visibility = View.GONE
            val r1 = row1Layout ?: return
            for (i in 1 until r1.childCount) {
                r1.getChildAt(i).visibility = View.GONE
            }
            card.setPadding(0, 0, 0, 0)
            card.background = null
            params.x = if (params.x > sw / 2) (sw - dp(48f).toInt()).coerceAtLeast(0) else dp(6f).toInt()
            params.y = params.y.coerceIn(dp(24f).toInt(), (sh - dp(60f).toInt()).coerceAtLeast(24))
        } else {
            val r1 = row1Layout ?: return
            for (i in 1 until r1.childCount) {
                r1.getChildAt(i).visibility = View.VISIBLE
            }
            row2Layout?.visibility = View.VISIBLE
            card.setPadding(dp(8f).toInt(), dp(7f).toInt(), dp(8f).toInt(), dp(7f).toInt())
            card.background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00F172A"))
                cornerRadius = dp(20f)
                setStroke(dp(1.2f).toInt(), Color.parseColor("#2C3E5B"))
            }
            params.x = savedBarX.coerceIn(0, (sw - dp(280f).toInt()).coerceAtLeast(0))
            params.y = savedBarY.coerceIn(dp(24f).toInt(), (sh - dp(96f).toInt()).coerceAtLeast(24))
        }
        runCatching { wm.updateViewLayout(card, params) }
    }

    private fun toggleDrawer(mode: DrawerMode) {
        activeDrawerMode = if (activeDrawerMode == mode) DrawerMode.NONE else mode
        refreshDrawerIfOpen()
    }

    private fun refreshDrawerIfOpen() {
        val drawer = drawerPanel ?: return
        drawer.removeAllViews()
        when (activeDrawerMode) {
            DrawerMode.NONE -> drawer.visibility = View.GONE
            DrawerMode.ADD_MANUAL -> {
                drawer.visibility = View.VISIBLE
                drawer.addView(buildManualActionsGrid())
            }
            DrawerMode.STEP_LIST -> {
                drawer.visibility = View.VISIBLE
                drawer.addView(buildCompactStepList())
            }
        }
    }

    private fun buildManualActionsGrid(): View {
        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(6f).toInt()
            setPadding(pad, pad, pad, pad)
            background = roundedBg("#0A101C", "#2C3E5B", radiusDp = 14f)
        }

        val r1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        r1.addView(
            createActionGridBtn("Clic único") {
                activeDrawerMode = DrawerMode.NONE
                refreshDrawerIfOpen()
                markAdButtonMode = false
                gestureCaptureActive = true
                updateCaptureLayerTouchability()
                updateLabels("Toca pantalla para Clic")
            },
            weightedBtnParams(1f),
        )
        r1.addView(
            createActionGridBtn("Deslizar") {
                activeDrawerMode = DrawerMode.NONE
                refreshDrawerIfOpen()
                markAdButtonMode = false
                gestureCaptureActive = true
                updateCaptureLayerTouchability()
                updateLabels("Desliza en pantalla")
            },
            weightedBtnParams(1f),
        )
        r1.addView(
            createActionGridBtn("Retardo 5s") {
                recordedSteps.add(LocalRouteStep(action = "wait", delayMs = 5_000L, label = "Retardo 5s"))
                lastActionTimeMs = System.currentTimeMillis()
                updateLabels("Retardo 5s añadido")
                activeDrawerMode = DrawerMode.NONE
                refreshDrawerIfOpen()
            },
            weightedBtnParams(1f, marginEndPx = 0),
        )

        val r2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(5f).toInt(), 0, 0)
        }
        r2.addView(
            createActionGridBtn("Atrás") {
                appendWaitIfNeeded()
                recordedSteps.add(LocalRouteStep(action = "back", delayMs = 1_500L, label = "Atrás global (BACK)"))
                lastActionTimeMs = System.currentTimeMillis()
                updateLabels("BACK añadido")
                onForwardBack()
                activeDrawerMode = DrawerMode.NONE
                refreshDrawerIfOpen()
            },
            weightedBtnParams(1f),
        )
        r2.addView(
            createActionGridBtn("Inicio") {
                recordedSteps.add(LocalRouteStep(action = "home", delayMs = 1_200L, label = "Inicio global (HOME)"))
                lastActionTimeMs = System.currentTimeMillis()
                updateLabels("HOME añadido")
                onForwardHome()
                activeDrawerMode = DrawerMode.NONE
                refreshDrawerIfOpen()
            },
            weightedBtnParams(1f),
        )
        r2.addView(
            createActionGridBtn("Reciente") {
                recordedSteps.add(LocalRouteStep(action = "recent_close", delayMs = 1_000L, label = "App reciente (Cerrar)"))
                lastActionTimeMs = System.currentTimeMillis()
                updateLabels("Cerrar reciente añadido")
                activeDrawerMode = DrawerMode.NONE
                refreshDrawerIfOpen()
            },
            weightedBtnParams(1f, marginEndPx = 0),
        )

        grid.addView(r1)
        grid.addView(r2)
        return grid
    }

    private fun buildCompactStepList(): View {
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(150f).toInt(),
            )
            background = roundedBg("#0A101C", "#2C3E5B", radiusDp = 14f)
            val pad = dp(6f).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (recordedSteps.isEmpty()) {
            list.addView(
                TextView(context).apply {
                    text = "Sin pasos aún. Usa ◉ para capturar imagen o + para añadir."
                    setTextColor(Color.parseColor("#94A3B8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setPadding(dp(6f).toInt(), dp(8f).toInt(), dp(6f).toInt(), dp(8f).toInt())
                }
            )
        } else {
            recordedSteps.forEachIndexed { idx, step ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val pV = dp(5f).toInt()
                    val pH = dp(8f).toInt()
                    setPadding(pH, pV, pH, pV)
                    background = roundedBg("#131D2E", null, radiusDp = 10f)
                }
                val title = step.label.ifBlank { step.action.uppercase() }
                val badge = TextView(context).apply {
                    text = "${idx + 1}. $title"
                    setTextColor(Color.parseColor(if (step.action == "find_image") "#D2F52C" else "#F1F5F9"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val delBtn = TextView(context).apply {
                    text = "×"
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#FF5C5C"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setPadding(dp(8f).toInt(), 0, dp(4f).toInt(), 0)
                    setOnClickListener {
                        if (idx in recordedSteps.indices) {
                            recordedSteps.removeAt(idx)
                            updateLabels("Paso eliminado")
                            refreshDrawerIfOpen()
                        }
                    }
                }
                row.addView(badge)
                row.addView(delBtn)
                list.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(4f).toInt() },
                )
            }
        }
        scroll.addView(list)
        return scroll
    }

    private fun startCropCaptureFlow() {
        val bar = barView
        val cap = captureView
        bar?.visibility = View.INVISIBLE
        cap?.visibility = View.INVISIBLE
        gestureCaptureActive = false
        markAdButtonMode = false
        activeDrawerMode = DrawerMode.NONE
        refreshDrawerIfOpen()
        updateCaptureLayerTouchability()

        mainHandler.postDelayed({
            onCaptureScreenshot { bitmap ->
                mainHandler.post {
                    if (bitmap == null || bitmap.isRecycled) {
                        bar?.visibility = View.VISIBLE
                        cap?.visibility = View.VISIBLE
                        updateLabels("Error de captura")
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

        val root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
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
                setStroke(dp(1.5f).toInt(), Color.parseColor("#D2F52C"))
            }
        }

        val title = TextView(context).apply {
            text = "Recortar imagen del botón"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        val subtitle = TextView(context).apply {
            text = "Ajusta el recuadro sobre el botón exacto para guardar la miniatura PNG."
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

        val cancelBtn = createMiniButton("Cancelar", "#1B283E", "#94A3B8") {
            removeCropOverlayInternal()
            barView?.visibility = View.VISIBLE
            captureView?.visibility = View.VISIBLE
            updateLabels("Recorte cancelado")
        }

        val confirmBtn = createMiniButton("Guardar recorte", "#D2F52C", "#121C00") {
            val cropRect = cropView.getSelectedBitmapRect()
            if (cropRect == null || cropRect.width() < 8 || cropRect.height() < 8) {
                subtitle.text = "Recuadro demasiado pequeño. Ajusta las esquinas."
                subtitle.setTextColor(Color.parseColor("#FF5C5C"))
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
                .ifBlank { "Imagen #${recordedSteps.count { it.action == "find_image" } + 1}" }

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
            updateLabels("$friendlyLabel ($centerX,$centerY)")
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
            updateLabels("Error recortador: ${err.localizedMessage}")
        }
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
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) moved = true
                        val (sw, sh) = getScreenSize()
                        params.x = (startX + dx.roundToInt()).coerceIn(0, (sw - targetView.width).coerceAtLeast(0))
                        params.y = (startY + dy.roundToInt()).coerceIn(0, (sh - targetView.height).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(targetView, params) }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved && onTap != null) onTap()
                        return true
                    }
                    else -> return false
                }
            }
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

    private fun createIconPill(
        symbol: String,
        bgHex: String,
        textHex: String,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = symbol
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Color.parseColor(textHex))
        background = roundedBg(bgHex, null, radiusDp = 999f)
        setOnClickListener { onClick() }
    }

    private fun createActionGridBtn(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        setTextColor(Color.parseColor("#D2F52C"))
        setPadding(dp(4f).toInt(), dp(8f).toInt(), dp(4f).toInt(), dp(8f).toInt())
        background = roundedBg("#131D2E", "#2C3E5B", radiusDp = 10f)
        setOnClickListener { onClick() }
    }

    private fun createMiniButton(
        label: String,
        bgHex: String,
        textHex: String,
        onClick: () -> Unit,
    ): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(Color.parseColor(textHex))
        setPadding(dp(6f).toInt(), dp(2f).toInt(), dp(6f).toInt(), dp(2f).toInt())
        minHeight = dp(40f).toInt()
        minimumHeight = dp(40f).toInt()
        minWidth = 0
        minimumWidth = 0
        background = roundedBg(bgHex, null, radiusDp = 12f)
        setOnClickListener { onClick() }
    }

    private fun roundedBg(bgHex: String, strokeHex: String?, radiusDp: Float = 10f): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(radiusDp)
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
            recordedSteps.add(LocalRouteStep(action = "wait", delayMs = rounded, label = "Retardo ${rounded / 1000.0}s"))
        }
    }

    private fun updateLabels(detail: String) {
        val adPart = if (markedAdCoords.isNotEmpty()) " • Ad" else ""
        countText?.text = "${recordedSteps.size} pasos$adPart"
        statusText?.text = detail.take(18)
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
        activeCropBitmap?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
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
        mainCard = null
        row1Layout = null
        row2Layout = null
        drawerPanel = null
        statusText = null
        countText = null
        markAdButton = null
        bubbleView = null
        gestureCaptureActive = false
        markAdButtonMode = false
        isMinimized = false
        activeDrawerMode = DrawerMode.NONE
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
            color = Color.parseColor("#D2F52C")
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D2F52C")
            style = Paint.Style.FILL
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0A101C")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val centerCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 239, 68, 68)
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
            canvas.drawRect(destRect.left, destRect.top, destRect.right, selectionRect.top, dimPaint)
            canvas.drawRect(destRect.left, selectionRect.bottom, destRect.right, destRect.bottom, dimPaint)
            canvas.drawRect(destRect.left, selectionRect.top, selectionRect.left, selectionRect.bottom, dimPaint)
            canvas.drawRect(selectionRect.right, selectionRect.top, destRect.right, selectionRect.bottom, dimPaint)
            canvas.drawRect(selectionRect, borderPaint)

            val cx = selectionRect.centerX()
            val cy = selectionRect.centerY()
            canvas.drawLine(cx - 12f, cy, cx + 12f, cy, centerCrossPaint)
            canvas.drawLine(cx, cy - 12f, cx, cy + 12f, centerCrossPaint)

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
