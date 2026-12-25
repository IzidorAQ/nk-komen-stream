package si.nkkomen.stream

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor

/** Platno grafike (enako kot spletni overlay); vsi položaji so v teh enotah. */
const val STAGE_W = 1920f
const val STAGE_H = 1080f

enum class LayerType { SCORE, IMAGE, TEXT }

/** Element grafike: tabla z rezultatom, slika (grb, sponzor) ali besedilo. x, y = zgornji levi kot. */
data class Layer(
    val id: String,
    val type: LayerType,
    val x: Float,
    val y: Float,
    val scale: Float = 1f,
    val visible: Boolean = true,
    /** Besedilo ali ime datoteke slike ("" = klubski grb). */
    val content: String = "",
) {
    val title: String get() = when (type) {
        LayerType.SCORE -> "Rezultat"
        LayerType.IMAGE -> if (content.isEmpty()) "Grb" else "Slika"
        LayerType.TEXT -> "Besedilo"
    }

    companion object {
        val DEFAULT = listOf(
            Layer("rezultat", LayerType.SCORE, 72f, 54f),
            Layer("grb", LayerType.IMAGE, 1738f, 54f),
        )

        fun toJson(layers: List<Layer>): String = JSONArray().also { a ->
            for (l in layers) a.put(JSONObject().put("id", l.id).put("type", l.type.name)
                .put("x", l.x.toDouble()).put("y", l.y.toDouble()).put("scale", l.scale.toDouble())
                .put("visible", l.visible).put("content", l.content))
        }.toString()

        fun fromJson(text: String): List<Layer> {
            val a = JSONArray(text)
            return (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Layer(o.getString("id"), LayerType.valueOf(o.getString("type")),
                    o.getDouble("x").toFloat(), o.getDouble("y").toFloat(), o.getDouble("scale").toFloat(),
                    o.optBoolean("visible", true), o.optString("content"))
            }
        }
    }
}

/** Vse, kar tabla z rezultatom pokaže v danem trenutku (če se ne spremeni, ni novega izrisa). */
data class ScoreView(
    val home: Team, val away: Team,
    val homeScore: Int, val awayScore: Int,
    val clock: ClockView,
    val added: Int,
    val homeScorers: List<Scorer>, val awayScorers: List<Scorer>,
    /** Rezultat ekipe, ki je pravkar zadela, je nekaj sekund rdeč. */
    val flash: String? = null,
) {
    companion object {
        fun of(s: MatchState, now: Long, flash: String?) = ScoreView(
            s.home, s.away, s.score(HOME), s.score(AWAY), s.clockView(now),
            if (s.status == "play") s.addedTime else 0,
            if (s.showScorers) s.scorers(HOME) else emptyList(),
            if (s.showScorers) s.scorers(AWAY) else emptyList(),
            flash,
        )
    }
}

/** Izris elementov na Canvas. Tabla ima mere in barve spletnega overlaya (public/overlay.css). */
class OverlayRenderer(private val context: Context, private val imageDir: File) {

    class Result(val bitmap: Bitmap?, val x: Float, val y: Float, val w: Float, val h: Float, val boxes: Map<String, RectF>)

    private val images = HashMap<String, Bitmap?>()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /**
     * Nariše vidne elemente v eno sliko, obrezano na njihov skupni okvir.
     * [k] = slikovne točke prenosa na enoto platna. Okviri (tudi skritih elementov) so v enotah platna.
     */
    fun render(layers: List<Layer>, score: ScoreView?, k: Float): Result {
        val boxes = LinkedHashMap<String, RectF>()
        for (l in layers) boxes[l.id] = box(l, score)
        val shown = layers.filter { it.visible && !(it.type == LayerType.SCORE && score == null) }
        if (shown.isEmpty()) return Result(null, 0f, 0f, 0f, 0f, boxes)

        val union = RectF(boxes.getValue(shown[0].id))
        for (l in shown) union.union(boxes.getValue(l.id))
        // Poravnano na cele točke, da se besedilo ne zamegli
        val left = floor(union.left * k).toInt().coerceAtLeast(0)
        val top = floor(union.top * k).toInt().coerceAtLeast(0)
        val right = ceil(union.right * k).toInt().coerceIn(left + 1, maxOf(left + 1, (STAGE_W * k).toInt()))
        val bottom = ceil(union.bottom * k).toInt().coerceIn(top + 1, maxOf(top + 1, (STAGE_H * k).toInt()))
        val bmp = Bitmap.createBitmap(right - left, bottom - top, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(-left.toFloat(), -top.toFloat())
        c.scale(k, k)
        for (l in shown) {
            val b = boxes.getValue(l.id)
            c.save()
            c.translate(b.left, b.top)
            c.scale(l.scale, l.scale)
            when (l.type) {
                LayerType.SCORE -> drawScore(c, score!!)
                LayerType.IMAGE -> image(l)?.let {
                    c.drawBitmap(it, null, RectF(0f, 0f, b.width() / l.scale, b.height() / l.scale), imagePaint)
                }
                LayerType.TEXT -> drawText(c, l.content)
            }
            c.restore()
        }
        val sw = STAGE_W * k; val sh = STAGE_H * k
        return Result(bmp, left * 100f / sw, top * 100f / sh, bmp.width * 100f / sw, bmp.height * 100f / sh, boxes)
    }

    /** Okvir elementa na platnu; element ne more iz slike. */
    private fun box(l: Layer, score: ScoreView?): RectF {
        val (w, h) = when (l.type) {
            LayerType.SCORE -> score?.let { scoreWidth(it) to scoreHeight(it) } ?: (BAR_W + CLOCK_W to BAR_H)
            LayerType.IMAGE -> image(l).let { b ->
                if (b == null) IMAGE_H to IMAGE_H else IMAGE_H * b.width / b.height to IMAGE_H
            }
            LayerType.TEXT -> textWidth(l.content) to TEXT_H
        }
        val sw = w * l.scale; val sh = h * l.scale
        val x = l.x.coerceIn(0f, maxOf(0f, STAGE_W - sw))
        val y = l.y.coerceIn(0f, maxOf(0f, STAGE_H - sh))
        return RectF(x, y, x + sw, y + sh)
    }

    private fun image(l: Layer): Bitmap? = images.getOrPut(l.content) {
        if (l.content.isEmpty()) BitmapFactory.decodeResource(context.resources, R.drawable.grb)
        else BitmapFactory.decodeFile(File(imageDir, l.content).path)
    }

    // ---------------- Tabla z rezultatom ----------------

    private fun style(size: Float, weight: Int, color: Int) {
        text.typeface = Typeface.create(Typeface.SANS_SERIF, weight, false)
        text.textSize = size
        text.color = color
        text.letterSpacing = 0f
        text.textScaleX = 1f
        text.fontFeatureSettings = "tnum"   // številke enake širine, da ura ne poskakuje
    }

    private fun overtimeWidth(s: ScoreView): Float {
        if (s.clock.overtime.isEmpty()) return 0f
        style(30f, 800, YELLOW)
        return text.measureText(s.clock.overtime) + 10f
    }

    private fun clockWidth(s: ScoreView): Float {
        style(36f, 800, Color.WHITE)
        return maxOf(CLOCK_W, text.measureText(s.clock.text) + overtimeWidth(s) + 44f)
    }

    private fun addedWidth(s: ScoreView): Float {
        if (s.added <= 0) return 0f
        style(30f, 900, Color.WHITE)
        return text.measureText("+${s.added}'") + 32f
    }

    private fun periodWidth(s: ScoreView): Float {
        if (s.clock.label.isEmpty()) return 0f
        style(21f, 800, NAVY)
        text.letterSpacing = 0.06f
        return text.measureText(s.clock.label) + 32f
    }

    private fun scoreWidth(s: ScoreView) = BAR_W + maxOf(clockWidth(s) + addedWidth(s), periodWidth(s))

    private fun scorerRows(s: ScoreView) = maxOf(s.homeScorers.size, s.awayScorers.size)

    private fun scoreHeight(s: ScoreView): Float {
        val rows = scorerRows(s)
        val list = if (rows > 0) rows * ROW_H + 16f else 0f
        val period = if (s.clock.label.isNotEmpty()) PERIOD_H else 0f
        val below = maxOf(list, period)
        return if (below > 0) BAR_H + 6f + below else BAR_H
    }

    private fun drawScore(c: Canvas, s: ScoreView) {
        val clockW = clockWidth(s)
        val addedW = addedWidth(s)
        val total = BAR_W + clockW + addedW
        c.save()
        c.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, total, BAR_H), 6f, 6f, Path.Direction.CW) })
        rect(c, 0f, 0f, total, BAR_H, NAVY)
        rect(c, TEAM_W - 10f, 0f, 10f, BAR_H, color(s.home.color))
        rect(c, TEAM_W + SCORE_W, 0f, 10f, BAR_H, color(s.away.color))
        name(c, s.home.name, 20f, TEAM_W - 30f, alignRight = true)
        name(c, s.away.name, TEAM_W + SCORE_W + 30f, BAR_W - 20f, alignRight = false)

        rect(c, TEAM_W, 0f, SCORE_W, BAR_H, Color.WHITE)
        val mid = TEAM_W + SCORE_W / 2
        style(46f, 900, NAVY)
        text.alpha = 128
        centered(c, ":", mid, BAR_H / 2 - 3f)
        style(46f, 900, if (s.flash == HOME) RED else NAVY)
        text.textAlign = Paint.Align.RIGHT
        c.drawText("${s.homeScore}", mid - 17f, baseline(BAR_H / 2), text)
        style(46f, 900, if (s.flash == AWAY) RED else NAVY)
        text.textAlign = Paint.Align.LEFT
        c.drawText("${s.awayScore}", mid + 17f, baseline(BAR_H / 2), text)

        rect(c, BAR_W, 0f, clockW, BAR_H, NAVY_2)
        val over = overtimeWidth(s)
        style(36f, 800, Color.WHITE)
        val tw = text.measureText(s.clock.text)
        val start = BAR_W + (clockW - tw - over) / 2
        text.textAlign = Paint.Align.LEFT
        c.drawText(s.clock.text, start, baseline(BAR_H / 2), text)
        if (over > 0) {
            style(30f, 800, YELLOW)
            c.drawText(s.clock.overtime, start + tw + 10f, baseline(BAR_H / 2), text)
        }
        if (addedW > 0) {
            rect(c, BAR_W + clockW, 0f, addedW, BAR_H, RED)
            style(30f, 900, Color.WHITE)
            centered(c, "+${s.added}'", BAR_W + clockW + addedW / 2, BAR_H / 2)
        }
        c.restore()

        val y = BAR_H + 6f
        val rows = scorerRows(s)
        if (rows > 0) {
            fill.color = PANEL
            c.drawRoundRect(RectF(0f, y, BAR_W, y + rows * ROW_H + 16f), 6f, 6f, fill)
            s.homeScorers.forEachIndexed { i, sc -> scorer(c, sc, 20f, TEAM_W - 20f, y + 8f + i * ROW_H, true) }
            s.awayScorers.forEachIndexed { i, sc ->
                scorer(c, sc, TEAM_W + SCORE_W + 20f, BAR_W - 20f, y + 8f + i * ROW_H, false)
            }
        }
        if (s.clock.label.isNotEmpty()) {
            val w = periodWidth(s)   // nastavi tudi pisavo
            fill.color = YELLOW
            c.drawRoundRect(RectF(BAR_W, y, BAR_W + w, y + PERIOD_H), 6f, 6f, fill)
            centered(c, s.clock.label, BAR_W + w / 2, y + PERIOD_H / 2)
        }
    }

    /** Dolgo ime se pomanjša, nato zoži, da se izpiše v celoti; šele nato odreže. */
    private fun name(c: Canvas, value: String, left: Float, right: Float, alignRight: Boolean) {
        val t = value.uppercase()
        var size = 32f
        style(size, 800, Color.WHITE)
        text.letterSpacing = 0.03f
        while (text.measureText(t) > right - left && size > 20f) { size -= 1f; text.textSize = size }
        val w = text.measureText(t)
        if (w > right - left) text.textScaleX = ((right - left) / w * 0.99f).coerceAtLeast(0.75f)
        val fit = TextUtils.ellipsize(t, text, right - left, TextUtils.TruncateAt.END).toString()
        text.textAlign = if (alignRight) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(fit, if (alignRight) right else left, baseline(BAR_H / 2), text)
    }

    /** Priimek krepko belo, minute sivo; pri domačih poravnano desno. */
    private fun scorer(c: Canvas, s: Scorer, left: Float, right: Float, top: Float, alignRight: Boolean) {
        val base = top + ROW_H / 2
        style(23f, 600, MUTED)
        val goals = TextUtils.ellipsize(s.goals, text, right - left, TextUtils.TruncateAt.END).toString()
        val gw = text.measureText(goals)
        style(23f, 700, Color.WHITE)
        val gap = if (s.player.isEmpty() || goals.isEmpty()) 0f else 7f
        val who = TextUtils.ellipsize(s.player, text, (right - left - gw - gap).coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
        val ww = text.measureText(who)
        val x = if (alignRight) right - ww - gap - gw else left
        text.textAlign = Paint.Align.LEFT
        c.drawText(who, x, baseline(base), text)
        style(23f, 600, MUTED)
        c.drawText(goals, x + ww + gap, baseline(base), text)
    }

    // ---------------- Besedilo ----------------

    private fun textWidth(t: String): Float { style(32f, 700, Color.WHITE); return text.measureText(t.ifBlank { " " }) + 40f }

    private fun drawText(c: Canvas, t: String) {
        val w = textWidth(t)
        fill.color = PANEL
        c.drawRoundRect(RectF(0f, 0f, w, TEXT_H), 6f, 6f, fill)
        centered(c, t, w / 2, TEXT_H / 2)
    }

    // ---------------- Pomožno ----------------

    private fun rect(c: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int) {
        fill.color = color
        c.drawRect(x, y, x + w, y + h, fill)
    }

    /** Osnovna črta, da so velike črke in številke navpično na sredini. */
    private fun baseline(cy: Float) = cy + text.textSize * 0.355f

    private fun centered(c: Canvas, t: String, cx: Float, cy: Float) {
        text.textAlign = Paint.Align.CENTER
        c.drawText(t, cx, baseline(cy), text)
    }

    private fun color(hex: String) = runCatching { Color.parseColor(hex) }.getOrDefault(Color.GRAY)

    private companion object {
        const val TEAM_W = 300f
        const val SCORE_W = 150f
        const val BAR_W = 2 * TEAM_W + SCORE_W
        const val BAR_H = 68f
        const val CLOCK_W = 136f
        const val ROW_H = 31f
        const val PERIOD_H = 40f
        const val TEXT_H = 60f
        const val IMAGE_H = 120f
        val NAVY = Color.rgb(13, 21, 38)
        val NAVY_2 = Color.rgb(29, 42, 69)
        val MUTED = Color.rgb(227, 233, 243)
        val YELLOW = Color.rgb(255, 210, 63)
        val RED = Color.rgb(225, 29, 72)
        val PANEL = Color.argb(219, 13, 21, 38)
    }
}
