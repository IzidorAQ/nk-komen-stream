package si.nkkomen.stream

import android.content.Context
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.pedro.library.view.OpenGlView
import java.io.File
import java.util.concurrent.Executors

/**
 * Poveže grafiko s sliko prenosa: petkrat na sekundo preveri, kaj je treba prikazati, in samo ob
 * spremembi (npr. nova sekunda ure) na ločeni niti nariše novo sliko ter jo preda GL-filtru.
 * Grafika je v predogledu, prenosu in posnetku.
 */
class OverlayController(
    context: Context,
    private val glView: OpenGlView,
    private val settings: Settings,
    private val match: MatchSource,
) {
    val imageDir = File(context.filesDir, "grafika").apply { mkdirs() }
    private val renderer = OverlayRenderer(context, imageDir)
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var filter: OverlayFilter? = null
    private var k = 1f
    private var lastFrame: Frame? = null
    private var rendering = false

    private var lastMatchId: String? = null
    private var lastHome = 0
    private var lastAway = 0
    private var flash: String? = null
    private var flashUntil = 0L

    /** Okviri elementov (enote platna 1920×1080) za urejevalnik. */
    var boxes: Map<String, RectF> = emptyMap()
        private set
    var onBoxes: (() -> Unit)? = null

    var layers: List<Layer> = settings.overlayLayers
        set(v) { field = v; refresh() }

    fun saveLayers() { settings.overlayLayers = layers }

    /** Vsebina ene slike grafike; enaka vsebina = ni novega izrisa. */
    private data class Frame(val layers: List<Layer>, val score: ScoreView?, val k: Float)

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, 200)
        }
    }

    /** Po vsakem zagonu predogleda (knjižnica ob ustavitvi filtre zavrže). */
    fun attach(quality: Quality) {
        // 4K: grafika v 1440p je še ostra, bitna slika pa pol manjša
        k = minOf(quality.width, 2560) / STAGE_W
        main.removeCallbacks(tick)
        if (!settings.overlayOn) { detach(); return }
        val f = OverlayFilter()
        filter = f
        lastFrame = null
        glView.setFilter(f)
        main.post(tick)
    }

    fun detach() {
        main.removeCallbacks(tick)
        if (filter != null) glView.clearFilters()
        filter = null
        lastFrame = null
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        executor.shutdown()
    }

    private fun refresh() {
        val f = filter ?: return
        if (rendering) return
        val frame = Frame(layers, scoreView(), k)
        if (frame == lastFrame) return
        lastFrame = frame
        rendering = true
        executor.execute {
            val r = runCatching { renderer.render(frame.layers, frame.score, frame.k) }
                .onFailure { Log.e("NKGrafika", "Izris", it) }.getOrNull()
            if (r != null) f.submit(r.bitmap, r.x, r.y, r.w, r.h)
            main.post {
                rendering = false
                if (r != null) { boxes = r.boxes; onBoxes?.invoke() }
                refresh()   // med izrisom se je lahko kaj spremenilo (npr. vlečenje)
            }
        }
    }

    private fun scoreView(): ScoreView? {
        val s = match.state ?: return null
        if (!s.showOverlay) return null
        val h = s.score(HOME); val a = s.score(AWAY)
        val now = System.currentTimeMillis()
        if (s.matchId == lastMatchId) {
            if (h > lastHome) { flash = HOME; flashUntil = now + 5000 }
            if (a > lastAway) { flash = AWAY; flashUntil = now + 5000 }
        }
        lastMatchId = s.matchId; lastHome = h; lastAway = a
        if (now >= flashUntil) flash = null
        return ScoreView.of(s, match.now(), flash)
    }
}
