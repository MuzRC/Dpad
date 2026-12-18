package com.muzrc.dpad.overlay

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.muzrc.dpad.R
import com.muzrc.dpad.data.DpadPrefs
import com.muzrc.dpad.voice.TranscriptStateHolder
import com.muzrc.dpad.voice.TranscriptUiState
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingCaptionOverlay(
    private val context: Context,
    private val prefs: DpadPrefs,
    private val onStopRequested: () -> Unit
) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val themedContext = ContextThemeWrapper(context, R.style.Theme_Dpad)
    private val inflater = LayoutInflater.from(themedContext)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    val isShowing: Boolean
        get() = rootView != null

    fun show(state: TranscriptUiState) {
        if (rootView == null) {
            attachView()
        }
        render(state)
    }

    fun hide() {
        val view = rootView ?: return
        runCatching { windowManager.removeViewImmediate(view) }
        rootView = null
        layoutParams = null
    }

    fun applyVisualPrefs() {
        val view = rootView ?: return
        view.findViewById<TextView>(R.id.tvCaptionText)
            .setTextSize(TypedValue.COMPLEX_UNIT_SP, prefs.captionFontSizeSp.toFloat())
        val params = layoutParams ?: return
        clampToScreen(params, view)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    fun onConfigurationChanged() {
        val view = rootView ?: return
        view.post {
            val activeView = rootView ?: return@post
            val activeParams = layoutParams ?: return@post
            clampToScreen(activeParams, activeView)
            prefs.captionX = activeParams.x
            prefs.captionY = activeParams.y
            runCatching { windowManager.updateViewLayout(activeView, activeParams) }
        }
    }

    fun render(state: TranscriptUiState) {
        val view = rootView ?: return
        val dot = view.findViewById<View>(R.id.viewCaptionDot)
        val badge = view.findViewById<TextView>(R.id.tvCaptionBadge)
        val status = view.findViewById<TextView>(R.id.tvCaptionStatus)
        val body = view.findViewById<TextView>(R.id.tvCaptionText)

        val sourceBadge = if (state.source == DpadPrefs.SOURCE_APP_AUDIO) {
            context.getString(R.string.caption_badge_tv_audio)
        } else {
            context.getString(R.string.caption_badge_mic)
        }
        badge.text = if (state.activeEngineLabel.isNotBlank()) {
            "$sourceBadge • ${state.activeEngineLabel}"
        } else {
            sourceBadge
        }

        val dotColorRes = when {
            !state.errorMessage.isNullOrBlank() -> R.color.status_error
            state.isProcessing || state.statusDetail.contains("Menyambung", ignoreCase = true) ->
                R.color.status_warn
            else -> R.color.accent_ok
        }
        dot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, dotColorRes))

        status.text = when {
            !state.errorMessage.isNullOrBlank() -> state.errorMessage
            state.isProcessing -> context.getString(R.string.caption_status_processing)
            state.statusDetail.isNotBlank() -> state.statusDetail
            else -> context.getString(R.string.caption_status_listening)
        }

        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, prefs.captionFontSizeSp.toFloat())
        val committed = state.fullTranscript.trim()
        val partial = state.livePartial.trim()

        body.text = when {
            committed.isNotEmpty() || partial.isNotEmpty() -> buildStyledCaption(committed, partial)
            !state.errorMessage.isNullOrBlank() -> state.errorMessage
            else -> context.getString(R.string.caption_status_ready)
        }
    }

    private fun buildStyledCaption(committed: String, partial: String): CharSequence {
        if (partial.isEmpty()) return committed
        val builder = SpannableStringBuilder()
        if (committed.isNotEmpty()) {
            builder.append(committed)
            builder.append('\n')
        }
        val start = builder.length
        builder.append(partial)
        val accentColor = ContextCompat.getColor(context, R.color.accent_primary)
        builder.setSpan(
            ForegroundColorSpan(accentColor),
            start,
            builder.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return builder
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachView() {
        val (screenW, _) = getScreenSize()
        val widthPx = (screenW - dp(32f)).coerceIn(dp(260f), dp(420f))

        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            x = prefs.captionX
            y = prefs.captionY
        }

        val view = inflater.inflate(R.layout.overlay_live_caption, null)

        val header = view.findViewById<View>(R.id.layoutCaptionHeader)
        setupDragListener(header, view, params)

        view.findViewById<ImageButton>(R.id.btnCaptionCopy).setOnClickListener {
            val text = TranscriptStateHolder.state.value.displayTranscript
            if (text.isNotBlank()) {
                runCatching {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Dpad Transcript", text))
                    Toast.makeText(
                        context,
                        context.getString(R.string.caption_copied_toast),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        view.findViewById<ImageButton>(R.id.btnCaptionClear).setOnClickListener {
            TranscriptStateHolder.clearTranscript()
        }

        view.findViewById<ImageButton>(R.id.btnCaptionStop).setOnClickListener {
            onStopRequested()
        }

        clampToScreen(params, view)
        val attached = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)

        if (attached) {
            rootView = view
            layoutParams = params
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDragListener(
        touchTarget: View,
        overlayView: View,
        params: WindowManager.LayoutParams
    ) {
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var dragging = false

        touchTarget.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        params.x = startX + dx.roundToInt()
                        params.y = startY - dy.roundToInt()
                        clampToScreen(params, overlayView)
                        runCatching { windowManager.updateViewLayout(overlayView, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        prefs.captionX = params.x
                        prefs.captionY = params.y
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun clampToScreen(params: WindowManager.LayoutParams, view: View) {
        val (screenW, screenH) = getScreenSize()
        val viewW = if (view.width > 0) view.width else params.width.coerceAtLeast(dp(260f))
        val viewH = if (view.height > 0) view.height else dp(120f)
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

    private fun dp(value: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).roundToInt()
    }
}
