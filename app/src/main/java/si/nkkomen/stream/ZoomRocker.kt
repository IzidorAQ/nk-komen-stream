package si.nkkomen.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Navpični drsnik za zoom (kot "rocker" na profesionalnih kamerah).
 * Palec na sredini = zoom miruje; gor = približuje, dol = oddaljuje;
 * dlje od sredine = hitreje. Ko palec zdrsne čez rob (na gumba 1x/5x),
 * se hitrost še naprej povečuje. Ob spustu se zoom takoj ustavi.
 */
class ZoomRocker @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    /**
     * Odmik palca od sredine: 0 = sredina, ±1 = rob drsnika, do ±[MAX_DEFLECTION] čez rob.
     * Pozitivno = gor (približaj). Ob spustu se pokliče z 0.
     */
    var onDeflection: ((Float) -> Unit)? = null
    var onTouchStart: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var deflection = 0f
    private var touching = false

    private val rect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = 0x88FFFFFF.toInt()
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88FFC107.toInt() }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        color = 0xAAFFFFFF.toInt()
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xDDFFFFFF.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        textSize = 22f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    /** Polovična višina aktivnega dela (od sredine do roba). */
    private val half get() = (height / 2f - 4f * density).coerceAtLeast(1f)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 14f * density
        val cy = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, bgPaint)

        // Oznake + / −
        val fm = textPaint.fontMetrics
        canvas.drawText("+", w / 2f, 8f * density - fm.ascent, textPaint)
        canvas.drawText("−", w / 2f, h - 8f * density - fm.descent, textPaint)

        // Polnilo od sredine do palca (nakazuje smer in hitrost)
        val knobY = cy - deflection.coerceIn(-1f, 1f) * half
        if (touching && abs(knobY - cy) > 1f) {
            rect.set(w * 0.2f, minOf(cy, knobY), w * 0.8f, maxOf(cy, knobY))
            canvas.drawRoundRect(rect, 6f * density, 6f * density, fillPaint)
        }
        // Sredinska črta (mirovanje) z mrtvim pasom
        canvas.drawLine(w * 0.15f, cy, w * 0.85f, cy, linePaint)

        // Ročica
        val kh = 10f * density
        rect.set(w * 0.12f, knobY - kh / 2, w * 0.88f, knobY + kh / 2)
        canvas.drawRoundRect(rect, kh / 2, kh / 2, knobPaint)

        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, borderPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                touching = true
                onTouchStart?.invoke()
                update(e.y)
            }
            // Dogodki prihajajo tudi, ko je palec izven drsnika (npr. na gumbu 1x/5x)
            MotionEvent.ACTION_MOVE -> update(e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                deflection = 0f
                onDeflection?.invoke(0f)
                invalidate()
            }
        }
        return true
    }

    private fun update(y: Float) {
        deflection = ((height / 2f - y) / half).coerceIn(-MAX_DEFLECTION, MAX_DEFLECTION)
        onDeflection?.invoke(deflection)
        invalidate()
    }

    companion object {
        /** Kako daleč čez rob drsnika (na gumba) se hitrost še povečuje. */
        const val MAX_DEFLECTION = 1.8f
    }
}
