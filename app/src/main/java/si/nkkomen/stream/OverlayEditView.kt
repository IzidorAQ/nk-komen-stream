package si.nkkomen.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** Urejevalnik postavitve: povleci = premakni, ščip = povečaj izbrani element. Predogled zapolni cel zaslon. */
@SuppressLint("ViewConstructor")
class OverlayEditView(context: Context, private val overlay: OverlayController) : View(context) {

    var selectedId: String? = overlay.layers.firstOrNull()?.id
        set(v) { field = v; invalidate(); onSelect?.invoke() }
    var onSelect: (() -> Unit)? = null

    val selected: Layer? get() = overlay.layers.find { it.id == selectedId }

    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; color = Color.WHITE; setShadowLayer(3 * d, 0f, 0f, Color.BLACK) }
    private val dash = DashPathEffect(floatArrayOf(8 * d, 6 * d), 0f)
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean { scaleSelected(det.scaleFactor); return true }
    })

    fun update(id: String, change: (Layer) -> Layer) {
        overlay.layers = overlay.layers.map { if (it.id == id) change(it) else it }
    }

    /** Povečava okoli sredine elementa. */
    fun scaleSelected(factor: Float) {
        val l = selected ?: return
        val b = overlay.boxes[l.id] ?: return
        val s = (l.scale * factor).coerceIn(0.3f, 5f)
        val r = s / l.scale
        update(l.id) {
            it.copy(scale = s, x = b.left - b.width() * (r - 1) / 2, y = b.top - b.height() * (r - 1) / 2)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); overlay.onBoxes = { invalidate() } }
    override fun onDetachedFromWindow() { overlay.onBoxes = null; super.onDetachedFromWindow() }

    private fun toView(b: RectF) = RectF(b.left * width / STAGE_W, b.top * height / STAGE_H,
        b.right * width / STAGE_W, b.bottom * height / STAGE_H)

    override fun onDraw(c: Canvas) {
        for (l in overlay.layers) {
            val r = toView(overlay.boxes[l.id] ?: continue)
            line.color = if (l.id == selectedId) Color.parseColor("#FFC107") else Color.WHITE
            line.pathEffect = if (l.visible) null else dash
            c.drawRect(r, line)
            val t = l.title + if (l.visible) "" else " (skrito)"
            c.drawText(t, r.left, if (r.top > 20 * d) r.top - 5 * d else r.bottom + 16 * d, label)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val slop = 16 * d
                // Zgornji element ima prednost (nariše se zadnji)
                val hit = overlay.layers.lastOrNull { l ->
                    overlay.boxes[l.id]?.let { toView(it).apply { inset(-slop, -slop) }.contains(e.x, e.y) } == true
                }
                if (hit != null) selectedId = hit.id
                dragging = hit != null
                lastX = e.x; lastY = e.y
                // Začni pri prikazanem položaju (shranjeni je lahko zunaj slike)
                if (hit != null) overlay.boxes[hit.id]?.let { b -> update(hit.id) { it.copy(x = b.left, y = b.top) } }
            }
            MotionEvent.ACTION_POINTER_DOWN -> dragging = false
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val dx = (e.x - lastX) * STAGE_W / width
                val dy = (e.y - lastY) * STAGE_H / height
                lastX = e.x; lastY = e.y
                selectedId?.let { id -> update(id) { it.copy(x = it.x + dx, y = it.y + dy) } }
            }
            MotionEvent.ACTION_UP -> onSelect?.invoke()
        }
        return true
    }
}
