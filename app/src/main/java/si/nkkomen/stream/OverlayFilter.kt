package si.nkkomen.stream

import android.graphics.Bitmap
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender

/**
 * En sam GL-filter za vso grafiko (vsak filter je dodaten prehod čez celo sliko, kar pri 4K greje telefon).
 * Slika in njen položaj se zamenjata skupaj na GL-niti, da grafika ob spremembi velikosti ne utripne.
 */
class OverlayFilter : ImageObjectFilterRender() {

    /** Položaj in velikost v odstotkih slike; bitmap = null → grafika skrita. */
    private class Content(val bitmap: Bitmap?, val x: Float, val y: Float, val w: Float, val h: Float)

    private val lock = Any()
    private var pending: Content? = null

    init {
        fragment = R.raw.overlay_fragment
        setAlpha(0f)
    }

    fun submit(bitmap: Bitmap?, x: Float, y: Float, w: Float, h: Float) = synchronized(lock) {
        pending?.bitmap?.recycle()   // še neprikazana slika je zastarela
        pending = Content(bitmap, x, y, w, h)
    }

    override fun drawFilter() {
        val c = synchronized(lock) { pending.also { pending = null } }
        if (c != null) {
            if (c.bitmap == null) {
                setAlpha(0f)
            } else {
                setImage(c.bitmap)
                setScale(c.w, c.h)
                setPosition(c.x, c.y)
                setAlpha(1f)
            }
        }
        super.drawFilter()
    }
}
