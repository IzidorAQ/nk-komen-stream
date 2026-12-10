package si.nkkomen.stream

import android.view.Choreographer
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.exp

/**
 * Gladek zoom: vrednost se vsako sličico zaslona premakne proti cilju.
 * Hitrost je v "stopnjah na sekundo" v logaritemski skali, zato je prehod
 * 1x→2x enako hiter kot 2x→4x (deluje naravno, kot pri profesionalnih kamerah).
 */
class SmoothZoom(
    private val apply: (Float) -> Unit,
    private val onChanged: (Float) -> Unit,
) : Choreographer.FrameCallback {

    var min = 1f
    var max = 1f
    var current = 1f
        private set
    private var target = 1f
    private var lastFrameNs = 0L
    private var running = false

    /** Hitrost v podvojitvah zooma na sekundo (npr. 0.5 = 1x→2x v 2 s). */
    var doublingsPerSecond = 0.6f

    fun setRange(min: Float, max: Float) {
        this.min = min
        this.max = max
        current = current.coerceIn(min, max)
        target = target.coerceIn(min, max)
    }

    /** Počasen, zvezen premik do vrednosti (gumbi 0,5x / 1x / 2x ...). */
    fun animateTo(value: Float) {
        target = value.coerceIn(min, max)
        if (!running) {
            running = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Takojšnja nastavitev (ščip z dvema prstoma) – prekine animacijo. */
    fun setImmediate(value: Float) {
        val v = value.coerceIn(min, max)
        target = v
        current = v
        apply(v)
        onChanged(v)
    }

    fun stop() {
        target = current
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        if (lastFrameNs == 0L) {
            lastFrameNs = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
            return
        }
        val dt = (frameTimeNanos - lastFrameNs) / 1_000_000_000f
        lastFrameNs = frameTimeNanos

        val cur = ln(current.toDouble())
        val tgt = ln(target.toDouble())
        val step = doublingsPerSecond * ln(2.0) * dt
        val diff = tgt - cur

        val next = if (abs(diff) <= step) tgt else cur + step * Math.signum(diff)
        current = exp(next).toFloat()
        apply(current)
        onChanged(current)

        if (abs(tgt - next) < 1e-4) {
            current = target
            running = false
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
}
