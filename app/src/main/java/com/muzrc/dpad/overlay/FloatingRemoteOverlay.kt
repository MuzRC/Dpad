package com.muzrc.dpad.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.muzrc.dpad.R
import com.muzrc.dpad.data.DpadPrefs
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingRemoteOverlay(
    private val context: Context,
    private val prefs: DpadPrefs,
    private val callback: RemoteActionCallback
) {

    interface RemoteActionCallback {
        fun onDpadUp()
        fun onDpadDown()
        fun onDpadLeft()
        fun onDpadRight()
        fun onDpadOk()
        fun onBack()
        fun onHome()
        fun onVolumeUp()
        fun onVolumeDown()
        fun onVolumeMute()
        fun onToggleVoiceTranscript()
        fun onUserClosedOverlay()
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val themedContext = ContextThemeWrapper(context, R.style.Theme_Dpad)
    private val inflater = LayoutInflater.from(themedContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var currentView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var activeRepeatRunnable: Runnable? = null
    private var isVoiceActive: Boolean = false

    val isShowing: Boolean
        get() = currentView != null

    fun show() {
        if (currentView != null) {
            applyVisualPrefs()
            return
        }
        attachCurrentModeView()
    }

    fun hide() {
        stopRepeat()
        val view = currentView ?: return
        runCatching { windowManager.removeViewImmediate(view) }
        currentView = null
        layoutParams = null
    }

    fun setMinimized(minimized: Boolean) {
        if (prefs.isMinimized == minimized && currentView != null) return
        prefs.isMinimized = minimized
        if (currentView != null) {
            hide()
            attachCurrentModeView()
        }
    }

    fun setVoiceActive(active: Boolean) {
        isVoiceActive = active
        val view = currentView ?: return
        if (!prefs.isMinimized) {
            applyVoiceButtonVisual(view)
        }
    }

    fun applyVisualPrefs() {
        val view = currentView ?: return
        val params = layoutParams ?: return
        val alpha = prefs.overlayAlphaPercent / 100f
        view.alpha = alpha

        if (prefs.isMinimized) {
            applyBubbleScaling(view)
        } else {
            applyPanelScaling(view)
            applyVoiceButtonVisual(view)
        }

        clampToScreen(params, view)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    fun onConfigurationChanged() {
        val view = currentView ?: return
        view.post {
            val activeView = currentView ?: return@post
            val activeParams = layoutParams ?: return@post
            clampToScreen(activeParams, activeView)
            prefs.overlayX = activeParams.x
            prefs.overlayY = activeParams.y
            runCatching { windowManager.updateViewLayout(activeView, activeParams) }
        }
    }

    private fun attachCurrentModeView() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.overlayX
            y = prefs.overlayY
        }

        val view = if (prefs.isMinimized) {
            createBubbleView(params)
        } else {
            createPanelView(params)
        }

        view.alpha = prefs.overlayAlphaPercent / 100f
        clampToScreen(params, view)

        val attached = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)

        if (attached) {
            currentView = view
            layoutParams = params
            view.post {
                val activeView = currentView ?: return@post
                val activeParams = layoutParams ?: return@post
                clampToScreen(activeParams, activeView)
                runCatching { windowManager.updateViewLayout(activeView, activeParams) }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createPanelView(params: WindowManager.LayoutParams): View {
        val view = inflater.inflate(R.layout.overlay_remote_panel, null)
        applyPanelScaling(view)
        applyVoiceButtonVisual(view)

        val dragHeader = view.findViewById<View>(R.id.layoutDragHeader)
        setupDragListener(dragHeader, view, params, onTap = null)

        view.findViewById<ImageButton>(R.id.btnVoice).setOnClickListener {
            vibrateTick()
            callback.onToggleVoiceTranscript()
        }
        view.findViewById<ImageButton>(R.id.btnMinimize).setOnClickListener {
            vibrateTick()
            setMinimized(true)
        }
        view.findViewById<ImageButton>(R.id.btnClose).setOnClickListener {
            vibrateTick()
            callback.onUserClosedOverlay()
        }

        setupRepeatableButton(view.findViewById(R.id.btnUp)) { callback.onDpadUp() }
        setupRepeatableButton(view.findViewById(R.id.btnDown)) { callback.onDpadDown() }
        setupRepeatableButton(view.findViewById(R.id.btnLeft)) { callback.onDpadLeft() }
        setupRepeatableButton(view.findViewById(R.id.btnRight)) { callback.onDpadRight() }

        view.findViewById<View>(R.id.btnOk).setOnClickListener {
            vibrateTick()
            callback.onDpadOk()
        }

        view.findViewById<View>(R.id.btnBack).setOnClickListener {
            vibrateTick()
            callback.onBack()
        }
        view.findViewById<View>(R.id.btnHome).setOnClickListener {
            vibrateTick()
            callback.onHome()
        }

        setupRepeatableButton(view.findViewById(R.id.btnVolDown)) { callback.onVolumeDown() }
        setupRepeatableButton(view.findViewById(R.id.btnVolUp)) { callback.onVolumeUp() }
        view.findViewById<View>(R.id.btnVolMute).setOnClickListener {
            vibrateTick()
            callback.onVolumeMute()
        }

        return view
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubbleView(params: WindowManager.LayoutParams): View {
        val view = inflater.inflate(R.layout.overlay_remote_bubble, null)
        applyBubbleScaling(view)
        setupDragListener(view, view, params) {
            vibrateTick()
            setMinimized(false)
        }
        return view
    }

    private fun applyVoiceButtonVisual(view: View) {
        val btnVoice = view.findViewById<ImageButton>(R.id.btnVoice) ?: return
        val tintColor = ContextCompat.getColor(
            context,
            if (isVoiceActive) R.color.status_error else R.color.accent_primary
        )
        btnVoice.imageTintList = ColorStateList.valueOf(tintColor)
    }

    private fun applyPanelScaling(view: View) {
        val scale = prefs.overlayScalePercent / 100f
        val root = view.findViewById<LinearLayout>(R.id.remoteRoot)
        val pad = dp(12f * scale)
        root.setPadding(pad, pad, pad, pad)

        val dpadSize = dp(180f * scale)
        val dirBtnSize = dp(50f * scale)
        val dirMargin = dp(8f * scale)
        val dirPad = dp(10f * scale)
        val okSize = dp(58f * scale)

        view.findViewById<FrameLayout>(R.id.dpadContainer).apply {
            updateSize(dpadSize, dpadSize)
            updateTopMargin(dp(8f * scale))
        }

        view.findViewById<ImageButton>(R.id.btnUp).apply {
            updateSize(dirBtnSize, dirBtnSize)
            setPadding(dirPad, dirPad, dirPad, dirPad)
            (layoutParams as? FrameLayout.LayoutParams)?.topMargin = dirMargin
        }
        view.findViewById<ImageButton>(R.id.btnDown).apply {
            updateSize(dirBtnSize, dirBtnSize)
            setPadding(dirPad, dirPad, dirPad, dirPad)
            (layoutParams as? FrameLayout.LayoutParams)?.bottomMargin = dirMargin
        }
        view.findViewById<ImageButton>(R.id.btnLeft).apply {
            updateSize(dirBtnSize, dirBtnSize)
            setPadding(dirPad, dirPad, dirPad, dirPad)
            (layoutParams as? FrameLayout.LayoutParams)?.marginStart = dirMargin
        }
        view.findViewById<ImageButton>(R.id.btnRight).apply {
            updateSize(dirBtnSize, dirBtnSize)
            setPadding(dirPad, dirPad, dirPad, dirPad)
            (layoutParams as? FrameLayout.LayoutParams)?.marginEnd = dirMargin
        }
        view.findViewById<TextView>(R.id.btnOk).apply {
            updateSize(okSize, okSize)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (14f * scale).coerceIn(11f, 20f))
        }

        val rowHeight = dp(40f * scale)
        view.findViewById<LinearLayout>(R.id.layoutNavRow).apply {
            updateSize(dpadSize, rowHeight)
            updateTopMargin(dp(10f * scale))
        }

        val volumeRow = view.findViewById<LinearLayout>(R.id.layoutVolumeRow)
        volumeRow.visibility = if (prefs.showVolumeButtons) View.VISIBLE else View.GONE
        volumeRow.updateSize(dpadSize, rowHeight)
        volumeRow.updateTopMargin(dp(8f * scale))

        val headerBtnSize = dp(30f * scale)
        view.findViewById<LinearLayout>(R.id.layoutDragHeader).updateSize(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(32f * scale)
        )
        view.findViewById<ImageButton>(R.id.btnVoice).updateSize(headerBtnSize, headerBtnSize)
        view.findViewById<ImageButton>(R.id.btnMinimize).updateSize(headerBtnSize, headerBtnSize)
        view.findViewById<ImageButton>(R.id.btnClose).updateSize(headerBtnSize, headerBtnSize)
        view.findViewById<TextView>(R.id.tvHeaderTitle)
            .setTextSize(TypedValue.COMPLEX_UNIT_SP, (11f * scale).coerceIn(9f, 15f))

        view.requestLayout()
    }

    private fun applyBubbleScaling(view: View) {
        val scale = prefs.overlayScalePercent / 100f
        val size = dp(54f * scale).coerceIn(dp(42f), dp(76f))
        val pad = dp(12f * scale)
        val root = view.findViewById<FrameLayout>(R.id.bubbleRoot)
        root.layoutParams = (root.layoutParams ?: ViewGroup.LayoutParams(size, size)).apply {
            width = size
            height = size
        }
        root.setPadding(pad, pad, pad, pad)
        root.requestLayout()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupRepeatableButton(button: View, action: () -> Unit) {
        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    vibrateTick()
                    action()
                    startRepeat(action)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    stopRepeat()
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun startRepeat(action: () -> Unit) {
        stopRepeat()
        val runnable = object : Runnable {
            override fun run() {
                vibrateTick()
                action()
                mainHandler.postDelayed(this, prefs.autoRepeatIntervalMs)
            }
        }
        activeRepeatRunnable = runnable
        mainHandler.postDelayed(runnable, INITIAL_REPEAT_DELAY_MS)
    }

    private fun stopRepeat() {
        activeRepeatRunnable?.let { mainHandler.removeCallbacks(it) }
        activeRepeatRunnable = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDragListener(
        touchTarget: View,
        overlayView: View,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)?
    ) {
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var isDragging = false

        touchTarget.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDragging = false
                    v.isPressed = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        params.x = startX + dx.roundToInt()
                        params.y = startY + dy.roundToInt()
                        clampToScreen(params, overlayView)
                        runCatching { windowManager.updateViewLayout(overlayView, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    if (isDragging) {
                        prefs.overlayX = params.x
                        prefs.overlayY = params.y
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        onTap?.invoke()
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun clampToScreen(params: WindowManager.LayoutParams, view: View) {
        val (screenW, screenH) = getScreenSize()
        val viewW = if (view.width > 0) view.width else dp(200f)
        val viewH = if (view.height > 0) view.height else dp(280f)
        val maxX = (screenW - viewW).coerceAtLeast(0)
        val maxY = (screenH - viewH).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
    }

    private fun getScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun vibrateTick() {
        if (!prefs.hapticFeedbackEnabled) return
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun dp(value: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).roundToInt()
    }

    private fun View.updateSize(widthPx: Int, heightPx: Int) {
        val lp = layoutParams ?: return
        lp.width = widthPx
        lp.height = heightPx
        layoutParams = lp
    }

    private fun View.updateTopMargin(topMarginPx: Int) {
        val lp = layoutParams as? ViewGroup.MarginLayoutParams ?: return
        lp.topMargin = topMarginPx
        layoutParams = lp
    }

    companion object {
        private const val INITIAL_REPEAT_DELAY_MS = 320L
    }
}
