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
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Custom sculpted circular D-Pad matching the physical TCL RC902V remote:
 * large light-grey directional ring with dark matte center OK button,
 * quadrant press highlights, subtle chevrons, haptics, and hold-to-repeat.
 */
class DpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Zone { NONE, UP, DOWN, LEFT, RIGHT, OK }

    var onZonePress: ((Zone) -> Unit)? = null
    var hapticsEnabled: Boolean = true

    private var activeZone: Zone = Zone.NONE
    private val repeatHandler = Handler(Looper.getMainLooper())
    private var repeatingRunnable: Runnable? = null

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66000000")
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#9AA2AD")
    }
    private val sectorHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#30000000")
    }
    private val innerGroovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#181C21")
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val centerPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3E4550")
    }
    private val centerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#474F5B")
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#737C88")
    }
    private val okTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9EA7B3")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val ringRect = RectF()
    private val chevronPath = Path()

    private var cx = 0f
    private var cy = 0f
    private var outerRadius = 0f
    private var centerRadius = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cx = w / 2f
        cy = h / 2f
        val size = min(w, h).toFloat()
        outerRadius = size * 0.46f
        centerRadius = outerRadius * 0.42f

        ringRect.set(cx - outerRadius, cy - outerRadius, cx + outerRadius, cy + outerRadius)
        ringPaint.shader = LinearGradient(
            cx, cy - outerRadius, cx, cy + outerRadius,
            Color.parseColor("#E1E6EC"),
            Color.parseColor("#BFC6CF"),
            Shader.TileMode.CLAMP
        )
        centerPaint.shader = LinearGradient(
            cx, cy - centerRadius, cx, cy + centerRadius,
            Color.parseColor("#353B45"),
            Color.parseColor("#1E2228"),
            Shader.TileMode.CLAMP
        )
        ringStrokePaint.strokeWidth = size * 0.008f
        innerGroovePaint.strokeWidth = size * 0.022f
        centerStrokePaint.strokeWidth = size * 0.008f
        chevronPaint.strokeWidth = size * 0.014f
        okTextPaint.textSize = centerRadius * 0.40f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Subtle drop shadow under the ring
        canvas.drawCircle(cx, cy + outerRadius * 0.04f, outerRadius * 1.01f, shadowPaint)

        // Outer light-grey ring
        canvas.drawCircle(cx, cy, outerRadius, ringPaint)

        // Highlight active directional wedge
        val startAngle = when (activeZone) {
            Zone.RIGHT -> -45f
            Zone.DOWN -> 45f
            Zone.LEFT -> 135f
            Zone.UP -> 225f
            else -> null
        }
        if (startAngle != null) {
            canvas.drawArc(ringRect, startAngle, 90f, true, sectorHighlightPaint)
        }

        // Crisp ring outline
        canvas.drawCircle(cx, cy, outerRadius, ringStrokePaint)

        // Subtle directional chevrons (minimal, classy, matching the clean ring aesthetic)
        val chevronDist = (outerRadius + centerRadius) * 0.51f
        val arm = outerRadius * 0.075f
        drawChevron(canvas, cx, cy - chevronDist, 0f, arm)       // UP
        drawChevron(canvas, cx, cy + chevronDist, 180f, arm)     // DOWN
        drawChevron(canvas, cx - chevronDist, cy, -90f, arm)     // LEFT
        drawChevron(canvas, cx + chevronDist, cy, 90f, arm)      // RIGHT

        // Dark recessed groove separating ring and OK center
        canvas.drawCircle(cx, cy, centerRadius + innerGroovePaint.strokeWidth * 0.45f, innerGroovePaint)

        // Center OK button
        canvas.drawCircle(
            cx,
            cy,
            centerRadius,
            if (activeZone == Zone.OK) centerPressedPaint else centerPaint
        )
        canvas.drawCircle(cx, cy, centerRadius, centerStrokePaint)

        // Very subtle "OK" hint in center (clean matte feel)
        val fm = okTextPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText("OK", cx, baseline, okTextPaint)
    }

    private fun drawChevron(canvas: Canvas, x: Float, y: Float, degrees: Float, arm: Float) {
        canvas.save()
        canvas.rotate(degrees, x, y)
        chevronPath.reset()
        chevronPath.moveTo(x - arm, y + arm * 0.45f)
        chevronPath.lineTo(x, y - arm * 0.45f)
        chevronPath.lineTo(x + arm, y + arm * 0.45f)
        canvas.drawPath(chevronPath, chevronPaint)
        canvas.restore()
    }

    private fun zoneAt(x: Float, y: Float): Zone {
        val dx = x - cx
        val dy = y - cy
        val dist = hypot(dx, dy)
        return when {
            dist <= centerRadius * 1.05f -> Zone.OK
            dist <= outerRadius * 1.06f -> {
                val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
                when {
                    angle >= -45.0 && angle < 45.0 -> Zone.RIGHT
                    angle >= 45.0 && angle < 135.0 -> Zone.DOWN
                    angle >= -135.0 && angle < -45.0 -> Zone.UP
                    else -> Zone.LEFT
                }
            }
            else -> Zone.NONE
        }
    }

    private fun fireZone(zone: Zone) {
        if (zone == Zone.NONE) return
        if (hapticsEnabled) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        onZonePress?.invoke(zone)
    }

    private fun stopRepeat() {
        repeatingRunnable?.let { repeatHandler.removeCallbacks(it) }
        repeatingRunnable = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val zone = zoneAt(event.x, event.y)
                if (zone == Zone.NONE) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                activeZone = zone
                invalidate()
                fireZone(zone)

                if (zone != Zone.OK) {
                    val runnable = object : Runnable {
                        override fun run() {
                            if (activeZone == zone) {
                                fireZone(zone)
                                repeatHandler.postDelayed(this, REPEAT_INTERVAL_MS)
                            }
                        }
                    }
                    repeatingRunnable = runnable
                    repeatHandler.postDelayed(runnable, INITIAL_REPEAT_DELAY_MS)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val current = zoneAt(event.x, event.y)
                if (current != activeZone) {
                    stopRepeat()
                    activeZone = Zone.NONE
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopRepeat()
                if (activeZone != Zone.NONE) {
                    activeZone = Zone.NONE
                    invalidate()
                }
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        stopRepeat()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val INITIAL_REPEAT_DELAY_MS = 400L
        private const val REPEAT_INTERVAL_MS = 140L
    }
}
