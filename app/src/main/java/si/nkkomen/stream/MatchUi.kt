package si.nkkomen.stream

import android.content.Intent
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import java.io.File

/** Upravljanje rezultata na zaslonu kamere, meni »Več« in urejevalnik postavitve grafike. */
class MatchUi(
    private val act: AppCompatActivity,
    private val settings: Settings,
    private val match: MatchSource,
    private val overlay: OverlayController,
    /** Vklop/izklop grafike med predogledom ali prenosom. */
    private val applyOverlay: () -> Unit,
    /** Odpiranje galerije ali brskalnika skrije kamero in bi prekinilo prenos. */
    private val isStreaming: () -> Boolean,
    private val pickImage: () -> Unit,
) {
    private val d = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val root: FrameLayout = act.findViewById(R.id.rootLayout)
    private val panel: LinearLayout = act.findViewById(R.id.scorePanel)

    private val btnHome = key("") { goal(HOME) }
    private val btnAway = key("") { goal(AWAY) }
    private val txtScore = TextView(act).apply {
        textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    private val txtClock = TextView(act).apply { textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
    private val btnStep = key("") {
        match.state?.nextSteps()?.firstOrNull()?.let { s -> match.act(s.label, s.run); refresh() }
    }
    private val btnUndo = key("↶") {
        match.undoLabel?.let { Toast.makeText(act, "Razveljavljeno: $it", Toast.LENGTH_SHORT).show() }
        match.undo(); refresh()
    }
    private val btnMore = key("Več") { showMenu() }
    private val btnOn = key("Grafika: vklopi") { settings.overlayOn = true; applyOverlay(); refresh() }
    private val row1 = LinearLayout(act)
    private val row2 = LinearLayout(act)

    private var editor: OverlayEditView? = null
    private var toolbar: View? = null
    private val hidden = ArrayList<View>()

    init {
        btnUndo.contentDescription = "Razveljavi"
        fun cell(w: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, dp(46), weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        row1.addView(btnHome, cell(0, 1f)); row1.addView(txtScore, cell(dp(76))); row1.addView(btnAway, cell(0, 1f))
        row2.addView(txtClock, cell(dp(70))); row2.addView(btnStep, cell(0, 1f))
        row2.addView(btnUndo, cell(dp(48))); row2.addView(btnMore, cell(dp(56)))
        panel.addView(btnOn, cell(dp(150)))
        panel.addView(row1, LinearLayout.LayoutParams(dp(PANEL_W), ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(row2, LinearLayout.LayoutParams(dp(PANEL_W), ViewGroup.LayoutParams.WRAP_CONTENT))
        // Na ožjih zaslonih bi se plošča prekrila z gumbom za prenos, zato gre nad spodnjo vrstico
        if (act.resources.configuration.screenWidthDp < 930) {
            (panel.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(84)
        }
        refresh()
    }

    private fun key(t: String, onClick: () -> Unit) = TextView(act).apply {
        text = t; textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setBackgroundResource(R.drawable.btn_preset)
        maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(5), 0, dp(5), 0)
        setOnClickListener { onClick() }
    }

    /** Kliče se tudi vsako sekundo (ura). */
    fun refresh() {
        val on = settings.overlayOn
        btnOn.visibility = if (on) View.GONE else View.VISIBLE
        row1.visibility = if (on) View.VISIBLE else View.GONE
        row2.visibility = row1.visibility
        if (!on) return
        val s = match.state
        val remote = match.isRemote
        // Pri spletnem overlayu rezultat vodi administracija na drugem telefonu
        val local = if (remote) View.GONE else View.VISIBLE
        btnHome.visibility = local; btnAway.visibility = local; btnUndo.visibility = local
        txtScore.text = s?.let { "${it.score(HOME)} : ${it.score(AWAY)}" } ?: "– : –"
        txtClock.text = s?.clockView(match.now())?.let { if (it.overtime.isEmpty()) it.text else "${it.text}\n${it.overtime}" } ?: "—"
        txtClock.textSize = if (s?.clockView(match.now())?.overtime.isNullOrEmpty()) 16f else 13f
        if (remote) {
            btnStep.text = if (match.online) "splet ✓" else "ni povezave"
            btnStep.setTextColor(Color.parseColor(if (match.online) "#B9F6CA" else "#FF8A80"))
            btnStep.isEnabled = false
        } else {
            btnHome.text = "+ ${s?.home?.name}"
            btnAway.text = "+ ${s?.away?.name}"
            btnStep.setTextColor(Color.WHITE)
            btnStep.isEnabled = true
            btnStep.text = s?.nextSteps()?.firstOrNull()?.label ?: "Konec"
            btnUndo.alpha = if (match.undoLabel == null) 0.4f else 1f
        }
    }

    private fun goal(team: String) {
        val name = match.state?.team(team)?.name ?: return
        match.act("Gol $name") { s, now -> s.addGoal(team, match.newId(), now) }
        refresh()
        Toast.makeText(act, "GOL: $name (strelec: Več → Goli, pomota: ↶)", Toast.LENGTH_SHORT).show()
    }

    // ---------------- Meni »Več« ----------------

    private fun column() = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
    private fun label(t: String) = TextView(act).apply { text = t; textSize = 14f; setPadding(0, dp(10), 0, 0) }
    private fun button(t: String, onClick: () -> Unit) = Button(act).apply { text = t; isAllCaps = false; setOnClickListener { onClick() } }
    private fun row(vararg v: View) = LinearLayout(act).apply {
        for (x in v) addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun showMenu() {
        val box = column()
        val dialog = AlertDialog.Builder(act).setTitle("Grafika in rezultat")
            .setView(ScrollView(act).apply { addView(box) })
            .setPositiveButton("Zapri", null).create()

        fun fill() {
            box.removeAllViews()
            fun go(name: String, change: (MatchState, Long) -> MatchState) { match.act(name, change); refresh(); fill() }
            val s = match.state
            if (!match.isRemote && s != null) {
                for (step in s.nextSteps()) box.addView(button(step.label) { go(step.label, step.run) })
                if (s.status == "play") {
                    box.addView(label("Ura: ${s.clockView(match.now()).text}"))
                    box.addView(row(*listOf("−1 min" to -60_000L, "−10 s" to -10_000L, "+10 s" to 10_000L, "+1 min" to 60_000L)
                        .map { (t, ms) -> button(t) { go("Popravek ure $t") { m, now -> m.adjustClock(ms, now) } } }.toTypedArray()))
                    box.addView(button(if (s.running) "Ustavi uro" else "Nadaljuj uro") {
                        go(if (s.running) "Ustavitev ure" else "Nadaljevanje ure") { m, now -> m.toggleClock(now) }
                    })
                    box.addView(label("Sodniški dodatek (min): ${if (s.addedTime > 0) "+${s.addedTime}" else "—"}"))
                    box.addView(HorizontalScrollView(act).apply {
                        addView(LinearLayout(act).apply {
                            for (n in 0..10) addView(button("$n") { go("Sodniški dodatek $n") { m, _ -> m.copy(addedTime = n) } },
                                LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT))
                        })
                    })
                }
                if (s.goals.isNotEmpty()) box.addView(label("Goli (dotik = strelec, minuta, izbris)"))
                for (g in s.sortedGoals) {
                    val who = g.player.ifEmpty { "vpiši strelca" }
                    box.addView(button("${s.team(g.team).name}: ${g.text}  $who") { editGoal(g) { refresh(); fill() } })
                }
                box.addView(CheckBox(act).apply {
                    text = "Strelci pod rezultatom"; isChecked = s.showScorers
                    setOnCheckedChangeListener { _, on -> match.act("Prikaz strelcev") { m, _ -> m.copy(showScorers = on) } }
                })
                box.addView(row(
                    button("Ekipi in trajanje") { dialog.dismiss(); editTeams() },
                    button("Nova tekma (0 : 0)") { match.newMatch(); refresh(); dialog.dismiss() },
                ))
            }
            box.addView(row(
                button("Uredi postavitev") { dialog.dismiss(); openEditor() },
                button("Vir rezultata") { dialog.dismiss(); editSource() },
            ))
            box.addView(button("Izklopi grafiko") { settings.overlayOn = false; applyOverlay(); refresh(); dialog.dismiss() })
        }
        fill()
        dialog.show()
    }

    private fun editGoal(g: Goal, done: () -> Unit) {
        val box = column()
        val player = EditText(act).apply { setText(g.player); hint = "Priimek"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val minute = EditText(act).apply { setText(g.minute); hint = "npr. 23 ali 45+2"; inputType = InputType.TYPE_CLASS_PHONE }
        val penalty = CheckBox(act).apply { text = "11 m"; isChecked = g.penalty }
        val own = CheckBox(act).apply { text = "Avtogol"; isChecked = g.ownGoal }
        box.addView(label("Strelec")); box.addView(player)
        box.addView(label("Minuta")); box.addView(minute)
        box.addView(row(penalty, own))
        AlertDialog.Builder(act).setTitle("Gol").setView(ScrollView(act).apply { addView(box) })
            .setPositiveButton("Shrani") { _, _ ->
                val m = MatchState.cleanMinute(minute.text.toString())
                if (m == null) Toast.makeText(act, "Minuta ni veljavna (npr. 23 ali 45+2) – ostane ${g.minute}", Toast.LENGTH_LONG).show()
                val next = g.copy(player = player.text.toString().trim().take(40), minute = m ?: g.minute,
                    penalty = penalty.isChecked, ownGoal = own.isChecked)
                match.act("Urejanje gola") { s, _ -> s.updateGoal(next) }
                done()
            }
            .setNeutralButton("Izbriši gol") { _, _ -> match.act("Brisanje gola") { s, _ -> s.removeGoal(g.id) }; done() }
            .setNegativeButton("Prekliči", null).show()
    }

    private fun editTeams() {
        val s = match.state ?: return
        val box = column()
        fun name(t: Team) = EditText(act).apply { setText(t.name); inputType = InputType.TYPE_CLASS_TEXT }
        val home = name(s.home); val away = name(s.away)
        val homeColor = ColorRow(s.home.color); val awayColor = ColorRow(s.away.color)
        fun number(v: Int) = EditText(act).apply { setText("$v"); inputType = InputType.TYPE_CLASS_NUMBER }
        val half = number(s.halfLength); val extra = number(s.extraLength)
        box.addView(label("Domači")); box.addView(home); box.addView(homeColor.view)
        box.addView(label("Gostje")); box.addView(away); box.addView(awayColor.view)
        box.addView(label("Polčas (min)")); box.addView(half)
        box.addView(label("Podaljšek (min)")); box.addView(extra)
        AlertDialog.Builder(act).setTitle("Ekipi in trajanje").setView(ScrollView(act).apply { addView(box) })
            .setPositiveButton("Shrani") { _, _ ->
                val h = half.text.toString().toIntOrNull()?.takeIf { it in 1..60 } ?: s.halfLength
                val e = extra.text.toString().toIntOrNull()?.takeIf { it in 1..30 } ?: s.extraLength
                val t1 = Team(home.text.toString().trim().take(40).ifEmpty { s.home.name }, homeColor.value)
                val t2 = Team(away.text.toString().trim().take(40).ifEmpty { s.away.name }, awayColor.value)
                match.act("Sprememba ekip in trajanja") { m, _ -> m.withLengths(h, e).copy(home = t1, away = t2) }
                // Za naslednjič: barva našega dresa in dolžina polčasa v tem tekmovanju
                listOf(t1, t2).find { it.name.equals(settings.teamName, true) }?.let { settings.teamColor = it.color }
                teamsFromTitle(settings.tplTitle, settings.teamName, settings.eventTitle)?.third
                    ?.takeIf { it.isNotEmpty() }?.let { settings.setCompHalf(it, h) }
                refresh()
            }
            .setNegativeButton("Prekliči", null).show()
    }

    /** Izbira barve dresa z dotikom. */
    private inner class ColorRow(var value: String) {
        val view = LinearLayout(act)
        init {
            val colors = COLORS.let { if (it.any { c -> c.equals(value, true) }) it else listOf(value) + it }
            for (c in colors) view.addView(TextView(act).apply {
                gravity = Gravity.CENTER; tag = c
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(runCatching { Color.parseColor(c) }.getOrDefault(Color.GRAY)); cornerRadius = 8 * d
                    setStroke(dp(1), Color.GRAY)
                }
                setOnClickListener { value = c; mark() }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            mark()
        }
        private fun mark() {
            for (i in 0 until view.childCount) (view.getChildAt(i) as TextView).let {
                val c = it.tag as String
                it.text = if (c.equals(value, true)) "✓" else ""
                it.setTextColor(if (c == "#FFFFFF" || c == "#FFD23F") Color.BLACK else Color.WHITE)
            }
        }
    }

    private fun editSource() {
        val box = column()
        val url = EditText(act).apply { setText(settings.overlayUrl); hint = "https://moj-overlay.onrender.com"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        box.addView(label("Prazno = rezultat vodiš na tem telefonu.\n\nNaslov spletnega overlaya = rezultat, uro in strelce vodi " +
            "druga oseba v administraciji (/admin), ta telefon jih samo prikaže. Strežnik odpri vsaj 5 minut pred tekmo."))
        box.addView(url)
        AlertDialog.Builder(act).setTitle("Vir rezultata").setView(ScrollView(act).apply { addView(box) })
            .setPositiveButton("Shrani") { _, _ ->
                val u = MatchSource.cleanUrl(url.text.toString())
                if (u == null) {
                    Toast.makeText(act, "Naslov ni veljaven – biti mora https://…", Toast.LENGTH_LONG).show()
                } else {
                    match.setUrl(u)
                    match.startPolling(act.lifecycleScope)
                    refresh()
                }
            }
            .setNeutralButton("Odpri administracijo") { _, _ ->
                val u = MatchSource.cleanUrl(url.text.toString())
                when {
                    u.isNullOrEmpty() -> Toast.makeText(act, "Najprej vpiši naslov.", Toast.LENGTH_SHORT).show()
                    isStreaming() -> Toast.makeText(act, "Med prenosom ne – kamera bi se ustavila.", Toast.LENGTH_LONG).show()
                    else -> runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$u/admin"))) }
                }
            }
            .setNegativeButton("Prekliči", null).show()
    }

    // ---------------- Urejevalnik postavitve ----------------

    val isEditing: Boolean get() = editor != null

    private fun openEditor() {
        if (isEditing) return
        for (i in 0 until root.childCount) root.getChildAt(i).let {
            if (it.id != R.id.surfaceView && it.visibility == View.VISIBLE) { it.visibility = View.INVISIBLE; hidden += it }
        }
        val e = OverlayEditView(act, overlay)
        root.addView(e, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        editor = e

        val bar = LinearLayout(act).apply { setBackgroundResource(R.drawable.panel); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        fun tool(t: String, w: Int, onClick: () -> Unit) = key(t, onClick).also {
            bar.addView(it, LinearLayout.LayoutParams(dp(w), dp(46)).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        tool("+ Slika", 72) {
            if (isStreaming()) Toast.makeText(act, "Slike dodaj pred prenosom (galerija ustavi kamero).", Toast.LENGTH_LONG).show()
            else { overlay.saveLayers(); pickImage() }
        }
        tool("+ Besedilo", 92) { editText(null) }
        tool("−", 46) { e.scaleSelected(1 / 1.1f) }
        tool("+", 46) { e.scaleSelected(1.1f) }
        val show = tool("Skrij", 72) { e.selectedId?.let { id -> e.update(id) { it.copy(visible = !it.visible) } }; e.onSelect?.invoke() }
        val edit = tool("Uredi", 64) { e.selected?.let { editText(it) } }
        val del = tool("Izbriši", 72) {
            e.selected?.let { l ->
                overlay.layers = overlay.layers.filter { it.id != l.id }
                if (l.content.isNotEmpty() && l.type == LayerType.IMAGE) File(overlay.imageDir, l.content).delete()
                e.selectedId = overlay.layers.firstOrNull()?.id
            }
        }
        tool("Ponastavi", 88) {
            overlay.layers = Layer.DEFAULT + overlay.layers.filter { l -> Layer.DEFAULT.none { it.id == l.id } }
        }
        tool("KONČANO", 92) { closeEditor() }
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(dp(12), dp(12), dp(12), dp(12))
        val holder = HorizontalScrollView(act).apply { addView(bar) }
        root.addView(holder, lp)
        toolbar = holder
        e.onSelect = {
            val l = e.selected
            show.text = if (l?.visible == false) "Prikaži" else "Skrij"
            edit.visibility = if (l?.type == LayerType.TEXT) View.VISIBLE else View.GONE
            // Vgrajena elementa se lahko le skrijeta
            del.visibility = if (l != null && Layer.DEFAULT.none { it.id == l.id }) View.VISIBLE else View.GONE
            // Orodna vrstica je vedno na nasprotni strani izbranega elementa
            val low = l?.let { overlay.boxes[it.id] }?.let { it.centerY() > STAGE_H / 2 } == true
            lp.gravity = (if (low) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
            holder.layoutParams = lp
        }
        e.onSelect?.invoke()
    }

    fun closeEditor() {
        if (!isEditing) return
        overlay.saveLayers()
        root.removeView(editor); root.removeView(toolbar)
        editor = null; toolbar = null
        for (v in hidden) v.visibility = View.VISIBLE
        hidden.clear()
    }

    private fun editText(layer: Layer?) {
        val input = EditText(act).apply { setText(layer?.content ?: ""); hint = "npr. Primorska članska liga · 13. krog"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        AlertDialog.Builder(act).setTitle("Besedilo na sliki").setView(column().apply { addView(input) })
            .setPositiveButton("V redu") { _, _ ->
                val t = input.text.toString().trim().take(80)
                if (t.isEmpty()) return@setPositiveButton
                if (layer != null) editor?.update(layer.id) { it.copy(content = t) }
                else add(Layer(match.newId(), LayerType.TEXT, 72f, 940f, content = t))
            }
            .setNegativeButton("Prekliči", null).show()
    }

    private fun add(l: Layer) {
        overlay.layers = overlay.layers + l
        overlay.saveLayers()
        editor?.selectedId = l.id
    }

    /** Slika iz galerije: pomanjšana kopija v aplikaciji (prosojnost PNG ostane). */
    fun addImage(uri: Uri) {
        runCatching {
            val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(act.contentResolver, uri)) { dec, info, _ ->
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val big = maxOf(info.size.width, info.size.height)
                if (big > 1000) dec.setTargetSize((info.size.width * 1000 / big).coerceAtLeast(1), (info.size.height * 1000 / big).coerceAtLeast(1))
            }
            val name = "${match.newId()}.png"
            File(overlay.imageDir, name).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            add(Layer(match.newId(), LayerType.IMAGE, 900f, 480f, content = name))
        }.onFailure { Toast.makeText(act, "Slike ni bilo mogoče dodati: ${it.message}", Toast.LENGTH_LONG).show() }
    }

    private companion object {
        const val PANEL_W = 300
        val COLORS = listOf("#3D9B3A", "#FFD23F", "#C8102E", "#1D4ED8", "#38BDF8", "#F97316", "#7C3AED", "#FFFFFF", "#111111", "#6B7280")
    }
}
