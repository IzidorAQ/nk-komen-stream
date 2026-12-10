package si.nkkomen.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Navpično, neskončno vrtljivo kolo ("thumb wheel"), videno s strani kot valj z rebri.
 * Poteg gor → [onSpin] s pozitivnim premikom (v pikslih), dol → negativnim.
 * Kolo nima konca in nima vztrajnosti: ob spustu se takoj ustavi.
 */
class ZoomWheel @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Premik prsta v pikslih (gor = +). */
    var onSpin: ((Float) -> Unit)? = null
    var onTouchStart: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var phase = 0.0          // zasuk valja v radianih
    private var lastY = 0f
    private var activePointer = -1

    private val ribCount = 18        // reber po celem obodu (vidna je polovica)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ribPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * resources.displayMetrics.density
        color = 0x88FFFFFF.toInt()
    }
    private val rect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Senčenje valja: robova temnejša, sredina svetlejša
        shadePaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xCC000000.toInt(), 0x33000000, 0x10FFFFFF, 0x33000000, 0xCC000000.toInt()),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
            Shader.TileMode.CLAMP,
        )
        bgPaint.color = 0x55000000
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 14f * density
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, bgPaint)
        canvas.drawRoundRect(rect, r, r, shadePaint)

        // Rebra: točke na obodu valja, projicirane na navpično os (y = R·sin θ)
        val pad = 6f * density
        val radius = (h - 2 * pad) / 2f
        val cy = h / 2f
        val step = 2 * PI / ribCount
        val base = phase - floor(phase / step) * step
        for (i in -ribCount..ribCount) {
            val theta = base + i * step
            if (theta <= -PI / 2 || theta >= PI / 2) continue
            val c = cos(theta).toFloat()          // 1 = proti gledalcu, 0 = na robu
            val y = cy - radius * sin(theta).toFloat()
            val inset = w * (0.18f + 0.10f * (1 - c))
            ribPaint.strokeWidth = (1f + 3f * c) * density
            ribPaint.color = ((40 + 170 * c).toInt() shl 24) or 0xFFFFFF
            canvas.drawLine(inset, y, w - inset, y, ribPaint)
        }
        canvas.drawRoundRect(rect, r, r, borderPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointer = e.getPointerId(0)
                lastY = e.y
                parent?.requestDisallowInterceptTouchEvent(true)
                onTouchStart?.invoke()
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = e.findPointerIndex(activePointer)
                if (idx < 0) return true
                val y = e.getY(idx)
                val dy = lastY - y
                lastY = y
                if (dy != 0f) {
                    val radius = (height - 12f * density) / 2f
                    phase += dy / radius
                    onSpin?.invoke(dy)
                    invalidate()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Če se dvigne prst, ki vrti, nadaljuj z drugim (brez skoka)
                val idx = e.actionIndex
                if (e.getPointerId(idx) == activePointer) {
                    val other = if (idx == 0) 1 else 0
                    activePointer = e.getPointerId(other)
                    lastY = e.getY(other)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointer = -1
            }
        }
        return true
    }
}
