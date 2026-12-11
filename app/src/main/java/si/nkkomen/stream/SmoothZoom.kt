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
    private var onArrived: (() -> Unit)? = null

    // Način hitrosti (drsnik): zoom se spreminja z dano hitrostjo, dokler je ta različna od 0
    private var velocityMode = false
    private var velocityTarget = 0f
    private var velocity = 0f

    /** Hitrost v podvojitvah zooma na sekundo (npr. 0.5 = 1x→2x v 2 s). */
    var doublingsPerSecond = 0.6f

    fun setRange(min: Float, max: Float) {
        this.min = min
        this.max = max
        current = current.coerceIn(min, max)
        target = target.coerceIn(min, max)
    }

    /** Počasen, zvezen premik do vrednosti (gumba 1x / 5x). [arrived] se pokliče ob prihodu. */
    fun animateTo(value: Float, arrived: (() -> Unit)? = null) {
        velocityMode = false
        target = value.coerceIn(min, max)
        onArrived = arrived
        if (abs(ln(target.toDouble()) - ln(current.toDouble())) < 1e-4) {
            onArrived = null
            arrived?.invoke()
            return
        }
        if (!running) {
            running = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Takojšnja nastavitev (ščip z dvema prstoma) – prekine animacijo. */
    fun setImmediate(value: Float) {
        if (running) stop()
        val v = value.coerceIn(min, max)
        target = v
        current = v
        apply(v)
        onChanged(v)
    }

    /**
     * Drsnik: hitrost v podvojitvah na sekundo (+ = približaj, − = oddalji).
     * Hitrost se mehko prilagaja (≈80 ms), 0 pa zoom ustavi takoj.
     */
    fun setVelocity(doublingsPerSec: Float) {
        if (doublingsPerSec == 0f) {
            if (velocityMode) stop()
            return
        }
        if (!velocityMode) {
            stop()
            velocityMode = true
            velocity = 0f
        }
        velocityTarget = doublingsPerSec
        if (!running) {
            running = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun stop() {
        velocityMode = false
        velocityTarget = 0f
        velocity = 0f
        onArrived = null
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

        if (velocityMode) {
            velocity += (velocityTarget - velocity) * (dt / 0.08f).coerceAtMost(1f)
            val next = (current * exp(velocity * ln(2.0) * dt).toFloat()).coerceIn(min, max)
            if (next != current) {
                current = next
                target = next
                apply(current)
                onChanged(current)
            }
            Choreographer.getInstance().postFrameCallback(this)
            return
        }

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
            val cb = onArrived
            onArrived = null
            cb?.invoke()
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
}
