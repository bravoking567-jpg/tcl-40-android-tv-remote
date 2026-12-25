package com.tclremote.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Tactile gesture touchpad matching the TCL RC902V dark-matte chassis.
 * Translates smooth thumb gestures into Android TV Remote Protocol v2 commands:
 * - Single-finger swipe / continuous drag -> D-Pad Up / Down / Left / Right
 * - Single tap -> OK / Select
 * - Long press -> Back
 * - Two-finger vertical drag -> Volume Up / Down
 */
class TouchpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Action { UP, DOWN, LEFT, RIGHT, OK, BACK, VOL_UP, VOL_DOWN }

    var onAction: ((Action) -> Unit)? = null
    var hapticsEnabled: Boolean = true

    private val density = resources.displayMetrics.density
    private val stepThresholdPx = 38f * density
    private val tapSlopPx = 14f * density
    private val volThresholdPx = 44f * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = Color.parseColor("#3E4652")
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E3540")
    }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#29303A")
    }
    private val touchGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2638BDF8")
    }
    private val touchCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA38BDF8")
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#6638BDF8")
    }
    private val feedbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D8E2EE")
        textAlign = Paint.Align.CENTER
        textSize = 18f * density
        isFakeBoldText = true
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6B7480")
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
    }
    private val hintSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#525B67")
        textAlign = Paint.Align.CENTER
        textSize = 10f * density
    }
    private val edgeArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#4C5563")
    }

    private val rect = RectF()
    private val cornerRadius = 24f * density
    private val arrowPath = Path()

    private var downX = 0f
    private var downY = 0f
    private var anchorX = 0f
    private var anchorY = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var isTouching = false
    private var hasDragged = false
    private var longPressTriggered = false
    private var twoFingerMode = false
    private var twoFingerAnchorY = 0f

    private var lastFeedbackLabel: String = ""
    private var lastFeedbackColor: Int = Color.parseColor("#38BDF8")
    private val handler = Handler(Looper.getMainLooper())
    private val clearFeedbackRunnable = Runnable {
        lastFeedbackLabel = ""
        invalidate()
    }
    private val longPressRunnable = Runnable {
        if (isTouching && !hasDragged && !twoFingerMode) {
            longPressTriggered = true
            emit(Action.BACK, "BACK", Color.parseColor("#F59E0B"))
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = borderPaint.strokeWidth
        rect.set(inset, inset, w - inset, h - inset)
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.parseColor("#1B1F25"),
            Color.parseColor("#14171C"),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Base sculpted matte touchpad surface
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)

        // Subtle tactile dot-grid matrix
        val spacing = 22f * density
        val pad = 20f * density
        var y = pad
        while (y < height - pad) {
            var x = pad
            while (x < width - pad) {
                canvas.drawCircle(x, y, 1.25f * density, dotPaint)
                x += spacing
            }
            y += spacing
        }

        // Subtle center guide crosshair
        val cx = width / 2f
        val cy = height / 2f
        val halfCross = 26f * density
        canvas.drawLine(cx - halfCross, cy, cx + halfCross, cy, crossPaint)
        canvas.drawLine(cx, cy - halfCross, cx, cy + halfCross, crossPaint)

        // Subtle edge chevrons
        val edgePad = 14f * density
        val arm = 5f * density
        drawEdgeChevron(canvas, cx, edgePad, 0f, arm)
        drawEdgeChevron(canvas, cx, height - edgePad, 180f, arm)
        drawEdgeChevron(canvas, edgePad, cy, -90f, arm)
        drawEdgeChevron(canvas, width - edgePad, cy, 90f, arm)

        // Active touch visual trail and glowing cursor
        if (isTouching) {
            if (!twoFingerMode && hasDragged) {
                canvas.drawLine(anchorX, anchorY, fingerX, fingerY, trailPaint)
            }
            canvas.drawCircle(fingerX, fingerY, 22f * density, touchGlowPaint)
            canvas.drawCircle(fingerX, fingerY, 5.5f * density, touchCorePaint)
        }

        // Center feedback badge or subtle usage hints
        if (lastFeedbackLabel.isNotEmpty()) {
            feedbackPaint.color = lastFeedbackColor
            val fm = feedbackPaint.fontMetrics
            canvas.drawText(lastFeedbackLabel, cx, cy - (fm.ascent + fm.descent) / 2f, feedbackPaint)
        } else if (!isTouching) {
            canvas.drawText("Swipe to navigate • Tap for OK", cx, cy + 40f * density, hintPaint)
            canvas.drawText("Hold: Back  •  2-finger swipe: Volume", cx, cy + 56f * density, hintSubPaint)
        }

        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint)
    }

    private fun drawEdgeChevron(canvas: Canvas, x: Float, y: Float, deg: Float, arm: Float) {
        canvas.save()
        canvas.rotate(deg, x, y)
        arrowPath.reset()
        arrowPath.moveTo(x - arm, y + arm * 0.5f)
        arrowPath.lineTo(x, y - arm * 0.5f)
        arrowPath.lineTo(x + arm, y + arm * 0.5f)
        canvas.drawPath(arrowPath, edgeArrowPaint)
        canvas.restore()
    }

    private fun emit(action: Action, label: String, color: Int = Color.parseColor("#38BDF8")) {
        if (hapticsEnabled) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        lastFeedbackLabel = label
        lastFeedbackColor = color
        handler.removeCallbacks(clearFeedbackRunnable)
        handler.postDelayed(clearFeedbackRunnable, 420L)
        onAction?.invoke(action)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isTouching = true
                hasDragged = false
                longPressTriggered = false
                twoFingerMode = false
                downX = event.x
                downY = event.y
                anchorX = event.x
                anchorY = event.y
                fingerX = event.x
                fingerY = event.y
                handler.removeCallbacks(longPressRunnable)
                handler.postDelayed(longPressRunnable, LONG_PRESS_MS)
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    twoFingerMode = true
                    hasDragged = true
                    handler.removeCallbacks(longPressRunnable)
                    twoFingerAnchorY = (event.getY(0) + event.getY(1)) / 2f
                    fingerX = (event.getX(0) + event.getX(1)) / 2f
                    fingerY = twoFingerAnchorY
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (twoFingerMode && event.pointerCount >= 2) {
                    val avgX = (event.getX(0) + event.getX(1)) / 2f
                    val avgY = (event.getY(0) + event.getY(1)) / 2f
                    fingerX = avgX
                    fingerY = avgY
                    val dy = avgY - twoFingerAnchorY
                    if (abs(dy) >= volThresholdPx) {
                        if (dy < 0) {
                            emit(Action.VOL_UP, "VOL +", Color.parseColor("#22C55E"))
                        } else {
                            emit(Action.VOL_DOWN, "VOL −", Color.parseColor("#22C55E"))
                        }
                        twoFingerAnchorY = avgY
                    }
                    invalidate()
                    return true
                }

                fingerX = event.x
                fingerY = event.y
                val totalDx = event.x - downX
                val totalDy = event.y - downY
                if (!hasDragged && (abs(totalDx) > tapSlopPx || abs(totalDy) > tapSlopPx)) {
                    hasDragged = true
                    handler.removeCallbacks(longPressRunnable)
                }

                if (hasDragged) {
                    val dx = event.x - anchorX
                    val dy = event.y - anchorY
                    if (abs(dx) >= stepThresholdPx || abs(dy) >= stepThresholdPx) {
                        if (abs(dx) >= abs(dy)) {
                            if (dx > 0) {
                                emit(Action.RIGHT, "→")
                            } else {
                                emit(Action.LEFT, "←")
                            }
                            anchorX = event.x
                            anchorY = event.y
                        } else {
                            if (dy > 0) {
                                emit(Action.DOWN, "↓")
                            } else {
                                emit(Action.UP, "↑")
                            }
                            anchorX = event.x
                            anchorY = event.y
                        }
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount <= 2) {
                    twoFingerMode = false
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                if (!hasDragged && !longPressTriggered && !twoFingerMode) {
                    emit(Action.OK, "OK", Color.parseColor("#22C55E"))
                }
                isTouching = false
                twoFingerMode = false
                performClick()
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                isTouching = false
                twoFingerMode = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    companion object {
        private const val LONG_PRESS_MS = 520L
    }
}
