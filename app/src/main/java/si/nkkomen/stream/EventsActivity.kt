package si.nkkomen.stream

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Seznam napovedanih YouTube dogodkov, ustvarjanje novih in izbira dogodka za prenos. */
class EventsActivity : AppCompatActivity() {

    private lateinit var settings: Settings
    private lateinit var auth: YouTubeAuth
    private lateinit var txtInfo: TextView
    private lateinit var list: ListView
    private var events: List<Broadcast> = emptyList()
    private var busy = false

    private val slo = Locale.forLanguageTag("sl-SI")
    private val zone = ZoneId.systemDefault()
    private val fmtDateTime = DateTimeFormatter.ofPattern("EEE d. M. yyyy 'ob' HH:mm", slo)
    private val fmtTitleDate = DateTimeFormatter.ofPattern("dd.MM.yyyy", slo)
    private val fmtShortDate = DateTimeFormatter.ofPattern("d. M.", slo)
    private val fmtTime = DateTimeFormatter.ofPattern("HH:mm", slo)

    // Izbira slike za thumbnail (obrazec jo nastavi prek tega callbacka)
    private var onThumbnailPicked: ((Uri?) -> Unit)? = null
    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        onThumbnailPicked?.invoke(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        auth = YouTubeAuth(this)

        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#121212"))
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun btn(t: String, onClick: () -> Unit) = Button(this).apply {
            text = t
            setOnClickListener { if (!busy) onClick() }
            bar.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = pad / 2 })
        }
        bar.addView(TextView(this).apply {
            text = "YouTube dogodki"
            textSize = 20f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btn("+ NOV DOGODEK") { showCreateForm() }
        btn("Osveži") { refresh(force = true) }
        btn("Brez dogodka") {
            settings.clearEvent()
            Toast.makeText(this, "Prenos bo uporabil ročni ključ iz Nastavitev.", Toast.LENGTH_LONG).show()
            updateInfo()
        }
        btn("Nazaj") { finish() }
        root.addView(bar)

        txtInfo = TextView(this).apply {
            setTextColor(Color.parseColor("#FFC107"))
            textSize = 15f
            setPadding(0, pad / 2, 0, pad / 2)
        }
        root.addView(txtInfo)

        list = ListView(this)
        list.setOnItemClickListener { _, _, pos, _ -> if (!busy) events.getOrNull(pos)?.let { showEventActions(it) } }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        updateInfo()
        refresh()
    }

    private var historyText: String? = null

    private fun updateInfo(extra: String? = null) {
        val sel = if (settings.eventId.isBlank()) "Izbran dogodek: — (ročni ključ iz Nastavitev)"
        else "Izbran dogodek: ${settings.eventTitle}"
        txtInfo.text = listOfNotNull(sel, historyText, extra).joinToString("\n")
    }

    /** Izvede klic z žetonom; napake pokaže v oknu. */
    private fun ytCall(what: String, block: suspend (YouTubeApi) -> Unit) {
        if (busy) return
        busy = true
        updateInfo("$what ...")
        lifecycleScope.launch {
            try {
                block(YouTubeApi(auth.token()))
                updateInfo()
            } catch (e: Exception) {
                updateInfo()
                AlertDialog.Builder(this@EventsActivity)
                    .setTitle("Napaka")
                    .setMessage(e.message ?: e.toString())
                    .setPositiveButton("V redu", null)
                    .show()
            } finally {
                busy = false
            }
        }
    }

    /** Seznam dogodkov + zgodovina tekem s kanala (ob odprtju, ročno ali če je starejša od 10 min). */
    private fun refresh(force: Boolean = false) = ytCall("Nalagam dogodke") { api ->
        loadEvents(api)
        if (force || System.currentTimeMillis() - settings.historySyncedAt > 10 * 60_000L) {
            updateInfo("Berem zgodovino tekem s kanala ...")
            historyText = try {
                val h = ChannelHistory.sync(api, settings)
                "Zgodovina s kanala: ${h.matches} tekem v ${h.competitions} tekmovanjih" +
                    if (h.skipped > 0) " (${h.skipped} prenosov z drugačnim naslovom preskočenih)" else ""
            } catch (e: Exception) {
                "Zgodovine s kanala ni bilo mogoče prebrati: ${e.message}"
            }
        }
    }

    private suspend fun loadEvents(api: YouTubeApi) {
        events = api.listUpcomingAndActive()
        val labels = events.map { b ->
            val time = b.scheduledStart?.atZone(zone)?.format(fmtDateTime) ?: "brez termina"
            val mark = if (b.id == settings.eventId) "▶ " else ""
            val state = when (b.lifeCycle) {
                "live" -> " · V ŽIVO"
                "testing", "testStarting" -> " · test"
                "liveStarting" -> " · začenja"
                else -> ""
            }
            "$mark${b.title}\n$time · ${privacyName(b.privacy)}$state"
        }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels.ifEmpty {
            listOf("Ni napovedanih dogodkov. Ustvari novega z »+ NOV DOGODEK«.")
        })
        if (events.isEmpty()) list.setOnItemClickListener(null)
        else list.setOnItemClickListener { _, _, pos, _ -> if (!busy) events.getOrNull(pos)?.let { showEventActions(it) } }
    }

    private fun privacyName(p: String) = YouTubeApi.PRIVACY.firstOrNull { it.first == p }?.second?.substringBefore(" (") ?: p

    private fun showEventActions(b: Broadcast) {
        val actions = arrayOf("Izberi za prenos", "Odpri v YouTube Studiu", "Odpri na YouTubu", "Izbriši dogodek")
        AlertDialog.Builder(this)
            .setTitle(b.title)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> selectEvent(b.id, b.title)
                    1 -> open("https://studio.youtube.com/video/${b.id}/livestreaming")
                    2 -> open("https://youtu.be/${b.id}")
                    3 -> AlertDialog.Builder(this)
                        .setMessage("Res izbrišem dogodek »${b.title}«?")
                        .setPositiveButton("Izbriši") { _, _ ->
                            ytCall("Brišem") { api ->
                                api.deleteBroadcast(b.id)
                                if (settings.eventId == b.id) settings.clearEvent()
                                loadEvents(api)
                            }
                        }
                        .setNegativeButton("Prekliči", null)
                        .show()
                }
            }
            .show()
    }

    private fun open(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    /** Poveže dogodek s pretokom aplikacije in ga izbere za naslednji prenos. */
    private fun selectEvent(id: String, title: String) = ytCall("Povezujem dogodek s pretokom") { api ->
        val stream = api.ensureStream(settings.ytStreamId.ifBlank { null })
        settings.ytStreamId = stream.id
        settings.ytStreamKey = stream.key
        api.bind(id, stream.id)
        settings.eventId = id
        settings.eventTitle = title
        Toast.makeText(this, "Izbran: $title", Toast.LENGTH_LONG).show()
        finish()
    }

    // ---------------- Obrazec za nov dogodek ----------------

    private fun showCreateForm() {
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, pad / 2, 0, 0) }
        fun <T> spinner(items: List<Pair<T, String>>, selected: T) = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, items.map { it.second })
            setSelection(items.indexOfFirst { it.first == selected }.coerceAtLeast(0))
        }

        var updateWhenLater: (() -> Unit)? = null
        // ---- Tekma: čim manj tipkanja (zgodovina, gumbi, samodejni naslednji krog) ----
        val lastT = runCatching { java.time.LocalTime.parse(settings.compTime(settings.lastCompetition) ?: settings.lastTime) }.getOrDefault(java.time.LocalTime.of(15, 0))
        var start = LocalDateTime.now().with(lastT).withSecond(0).withNano(0)
        if (start.isBefore(LocalDateTime.now())) start = start.plusDays(1)
        var home = settings.lastHome

        val btnHome = Button(this)
        val opponent = android.widget.AutoCompleteTextView(this).apply {
            hint = "Nasprotnik (npr. Košana)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            threshold = 1
            setAdapter(ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, settings.opponents))
        }
        val competition = android.widget.AutoCompleteTextView(this).apply {
            hint = "Tekmovanje"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            threshold = 1
            setText(settings.lastCompetition)
            setAdapter(ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, settings.competitions))
        }
        val round = EditText(this).apply {
            hint = "npr. 13 ali Polfinale"
            inputType = InputType.TYPE_CLASS_TEXT
            gravity = Gravity.CENTER
            val next = settings.lastRound(settings.lastCompetition) + 1
            setText(next.toString())
        }
        val title = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val desc = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
        }
        val privacy = spinner(YouTubeApi.PRIVACY, settings.tplPrivacy)
        val category = spinner(YouTubeApi.CATEGORIES, settings.tplCategory)
        val latency = spinner(YouTubeApi.LATENCY, settings.tplLatency)
        val tags = EditText(this).apply { setText(settings.tplTags); inputType = InputType.TYPE_CLASS_TEXT }
        val dvr = CheckBox(this).apply { text = "DVR (gledalci lahko previjejo nazaj)"; isChecked = settings.tplDvr }
        val kids = CheckBox(this).apply { text = "Namenjeno otrokom"; isChecked = settings.tplKids }
        var playlists: List<Pair<String, String>> = listOf("" to "— brez —")
        val playlist = spinner(playlists, "")
        val btnThumb = Button(this).apply { text = "Izberi thumbnail (neobvezno)" }
        var thumbUri: Uri? = null
        val saveTpl = CheckBox(this).apply { text = "Shrani nastavitve kot privzete za naslednjič"; isChecked = true }

        // Naslov in opis se sproti izpolnita iz predloge, dokler ju ne spremeniš ročno
        var titleEdited = false
        var descEdited = false
        var programmatic = false
        fun match() = TitleBuilder.Match(
            team = settings.teamName,
            opponent = opponent.text.toString(),
            home = home,
            round = round.text.toString(),
            competition = competition.text.toString(),
            date = start.format(fmtTitleDate),
            time = start.format(fmtTime),
        )
        fun refill() {
            programmatic = true
            if (!titleEdited) title.setText(TitleBuilder.build(settings.tplTitle, match()))
            if (!descEdited) desc.setText(TitleBuilder.build(settings.tplDescription, match()))
            programmatic = false
        }
        fun watcher(onEdit: () -> Unit) = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (!programmatic) onEdit() }
        }
        opponent.addTextChangedListener(watcher { refill() })
        round.addTextChangedListener(watcher { refill() })
        competition.addTextChangedListener(watcher { refill() })
        title.addTextChangedListener(watcher { titleEdited = true })
        desc.addTextChangedListener(watcher { descEdited = true })

        fun updateHome() {
            btnHome.text = if (home) "${settings.teamName} DOMA  ⇄" else "${settings.teamName} V GOSTEH  ⇄"
        }
        btnHome.setOnClickListener { home = !home; updateHome(); refill() }
        updateHome()

        // Vrstica hitrih gumbov (zgodovina); dolg pritisk = odstrani iz zgodovine
        fun chipRow(items: List<String>, onPick: (String) -> Unit, onForget: ((String) -> Unit)?): View {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (item in items) {
                row.addView(Button(this).apply {
                    text = item
                    isAllCaps = false
                    textSize = 13f
                    minHeight = 0; minimumHeight = 0
                    setOnClickListener { onPick(item) }
                    if (onForget != null) setOnLongClickListener {
                        onForget(item)
                        row.removeView(this)
                        Toast.makeText(this@EventsActivity, "»$item« odstranjen iz seznama", Toast.LENGTH_SHORT).show()
                        true
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = pad / 3 })
            }
            return android.widget.HorizontalScrollView(this).apply { addView(row); isHorizontalScrollBarEnabled = false }
        }
        fun putText(e: EditText, v: String) { e.setText(v); e.setSelection(e.text.length) }
        // Nasprotniki se prikažejo za izbrano tekmovanje
        val oppChips = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun rebuildOpponents() {
            val comp = competition.text.toString()
            val forComp = settings.opponentsFor(comp)
            oppChips.removeAllViews()
            if (forComp.isNotEmpty()) oppChips.addView(chipRow(forComp,
                { putText(opponent, it); opponent.dismissDropDown() }, { settings.forgetOpponent(comp, it) }))
            opponent.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line,
                (forComp + settings.opponents).distinct()))
        }
        fun selectPlaylist(id: String) {
            playlist.setSelection(playlists.indexOfFirst { it.first == id }.coerceAtLeast(0))
        }
        // Ob izbiri tekmovanja: naslednji krog, njegova ura, predvajalni seznam in nasprotniki
        var appliedComp = ""
        fun applyCompetition(c: String) {
            appliedComp = c.trim().lowercase()
            putText(round, (settings.lastRound(c) + 1).toString())
            settings.compTime(c)?.let { t ->
                runCatching { java.time.LocalTime.parse(t) }.getOrNull()?.let {
                    start = start.withHour(it.hour).withMinute(it.minute)
                }
            }
            selectPlaylist(settings.compPlaylist(c) ?: settings.tplPlaylist)
            rebuildOpponents()
            updateWhenLater?.invoke()
            refill()
        }
        competition.setOnItemClickListener { _, _, _, _ -> applyCompetition(competition.text.toString()) }
        competition.addTextChangedListener(watcher {
            val c = competition.text.toString().trim()
            val known = settings.competitions.firstOrNull { it.equals(c, ignoreCase = true) }
            if (known != null && c.lowercase() != appliedComp) applyCompetition(c) else rebuildOpponents()
        })
        rebuildOpponents()

        // Krog: − / polje / +
        fun bumpRound(delta: Int) {
            val n = round.text.toString().trim().toIntOrNull() ?: 0
            putText(round, (n + delta).coerceAtLeast(1).toString())
        }
        val roundRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(context).apply { text = "−"; setOnClickListener { bumpRound(-1) } })
            addView(round, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(context).apply { text = "+"; setOnClickListener { bumpRound(1) } })
            addView(Button(context).apply {
                text = "brez kroga"; isAllCaps = false
                setOnClickListener { putText(round, "") }
            })
        }

        // Datum: hitri gumbi + izbira; ura posebej
        val btnDate = Button(this)
        val btnTime = Button(this)
        fun updateWhen() {
            btnDate.text = start.format(fmtDateTime).substringBefore(" ob")
            btnTime.text = "Ura " + start.format(fmtTime)
        }
        fun setDate(date: java.time.LocalDate) { start = start.with(date); updateWhen(); refill() }
        val today = java.time.LocalDate.now()
        fun nextDow(dow: java.time.DayOfWeek) = today.with(java.time.temporal.TemporalAdjusters.nextOrSame(dow))
        val dateChoices = listOf(
            "Danes" to today,
            "Jutri" to today.plusDays(1),
            "Sob " + nextDow(java.time.DayOfWeek.SATURDAY).format(fmtShortDate) to nextDow(java.time.DayOfWeek.SATURDAY),
            "Ned " + nextDow(java.time.DayOfWeek.SUNDAY).format(fmtShortDate) to nextDow(java.time.DayOfWeek.SUNDAY),
        )
        val dateRow = chipRow(dateChoices.map { it.first }, { label -> dateChoices.first { it.first == label }.second.let(::setDate) }, null)
        btnDate.setOnClickListener {
            DatePickerDialog(this, { _, y, m, day -> setDate(java.time.LocalDate.of(y, m + 1, day)) },
                start.year, start.monthValue - 1, start.dayOfMonth).show()
        }
        btnTime.setOnClickListener {
            TimePickerDialog(this, { _, h, min ->
                start = start.withHour(h).withMinute(min); updateWhen(); refill()
            }, start.hour, start.minute, true).show()
        }
        val whenRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btnDate, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(btnTime)
        }
        val btnWhen = btnDate   // za opozorilo "v preteklosti"
        updateWhenLater = { updateWhen() }
        appliedComp = competition.text.toString().trim().lowercase()
        updateWhen()
        refill()

        btnThumb.setOnClickListener {
            onThumbnailPicked = { uri ->
                thumbUri = uri
                btnThumb.text = if (uri != null) "Thumbnail: izbran ✓ (dotik za zamenjavo)" else "Izberi thumbnail (neobvezno)"
            }
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }

        form.addView(btnHome)
        form.addView(label("Nasprotnik")); form.addView(opponent)
        form.addView(oppChips)
        form.addView(label("Tekmovanje")); form.addView(competition)
        form.addView(chipRow(settings.competitions, { c ->
            putText(competition, c)   // sproži applyCompetition prek watcherja
            competition.dismissDropDown()
        }, { settings.forgetCompetition(it) }))
        form.addView(label("Krog")); form.addView(roundRow)
        form.addView(label("Datum in ura")); form.addView(dateRow); form.addView(whenRow)
        form.addView(label("Naslov (predogled – lahko ga urediš)")); form.addView(title)
        form.addView(Button(this).apply {
            text = "Uredi predlogo naslova"; isAllCaps = false
            setOnClickListener { editTemplate { titleEdited = false; descEdited = false; updateHome(); refill() } }
        })
        form.addView(label("Opis")); form.addView(desc)
        form.addView(btnThumb)
        form.addView(label("Zasebnost")); form.addView(privacy)
        form.addView(label("Kategorija")); form.addView(category)
        form.addView(label("Zamik (latenca)")); form.addView(latency)
        form.addView(label("Oznake (ločene z vejico)")); form.addView(tags)
        form.addView(label("Predvajalni seznam")); form.addView(playlist)
        form.addView(dvr); form.addView(kids)
        form.addView(TextView(this).apply {
            text = "Monetizacije prek API ni mogoče nastaviti – velja privzeta nastavitev kanala v YouTube Studiu."
            setPadding(0, pad / 2, 0, 0)
            alpha = 0.7f
        })
        form.addView(saveTpl)

        // Predvajalne sezname naloži v ozadju
        lifecycleScope.launch {
            runCatching { YouTubeApi(auth.token()).listPlaylists() }.onSuccess { pl ->
                playlists = listOf("" to "— brez —") + pl
                playlist.adapter = ArrayAdapter(this@EventsActivity, android.R.layout.simple_spinner_dropdown_item, playlists.map { it.second })
                selectPlaylist(settings.compPlaylist(competition.text.toString()) ?: settings.tplPlaylist)
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Nov YouTube dogodek")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Ustvari", null)
            .setNegativeButton("Prekliči", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (opponent.text.isBlank()) {
                    opponent.error = "Vpiši nasprotnika"
                    return@setOnClickListener
                }
                if (title.text.isBlank()) { title.error = "Naslov je obvezen"; return@setOnClickListener }
                val startInstant = start.atZone(zone).toInstant()
                if (startInstant.isBefore(Instant.now().minusSeconds(60))) {
                    btnWhen.error = "Začetek je v preteklosti"
                    Toast.makeText(this, "Začetek je v preteklosti.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val privacyV = YouTubeApi.PRIVACY[privacy.selectedItemPosition].first
                val categoryV = YouTubeApi.CATEGORIES[category.selectedItemPosition].first
                val latencyV = YouTubeApi.LATENCY[latency.selectedItemPosition].first
                val playlistV = playlists.getOrNull(playlist.selectedItemPosition)?.first.orEmpty()
                val tagList = tags.text.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                // Zapomni si vnose za naslednjič (nasprotnik, tekmovanje, krog, doma/v gosteh, ura)
                settings.rememberOpponent(competition.text.toString(), opponent.text.toString())
                settings.setCompTime(competition.text.toString(), start.format(fmtTime))
                settings.setCompPlaylist(competition.text.toString(), playlistV)
                settings.rememberCompetition(competition.text.toString())
                settings.lastCompetition = competition.text.toString()
                round.text.toString().trim().toIntOrNull()?.let { settings.setLastRound(competition.text.toString(), it) }
                settings.lastHome = home
                settings.lastTime = start.format(fmtTime)
                if (saveTpl.isChecked) {
                    settings.tplPrivacy = privacyV
                    settings.tplCategory = categoryV
                    settings.tplLatency = latencyV
                    settings.tplTags = tags.text.toString()
                    settings.tplPlaylist = playlistV
                    settings.tplDvr = dvr.isChecked
                    settings.tplKids = kids.isChecked
                }
                dialog.dismiss()
                val thumb = thumbUri
                ytCall("Ustvarjam dogodek") { api ->
                    val jpeg = thumb?.let { loadThumbnail(it) }
                    val warnings = ArrayList<String>()
                    val id = api.createEvent(EventDraft(
                        title = title.text.toString().trim(),
                        description = desc.text.toString().trim(),
                        start = startInstant,
                        privacy = privacyV,
                        categoryId = categoryV,
                        latency = latencyV,
                        dvr = dvr.isChecked,
                        madeForKids = kids.isChecked,
                        tags = tagList,
                        playlistId = playlistV.ifBlank { null },
                        thumbnailJpeg = jpeg,
                    ), warnings)
                    loadEvents(api)
                    onCreated(id, title.text.toString().trim(), warnings)
                }
            }
        }
        dialog.show()
    }

    /** Urejanje predloge naslova/opisa in imena ekipe. */
    private fun editTemplate(onSaved: () -> Unit) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, pad / 2, 0, 0) }
        val team = EditText(this).apply { setText(settings.teamName) }
        val t = EditText(this).apply { setText(settings.tplTitle) }
        val dsc = EditText(this).apply { setText(settings.tplDescription); minLines = 2 }
        l.addView(label("Ime naše ekipe")); l.addView(team)
        l.addView(label("Predloga naslova")); l.addView(t)
        l.addView(label("Predloga opisa")); l.addView(dsc)
        l.addView(label("Oznake: ${TitleBuilder.LEGEND}\nPrazna polja se izpustijo skupaj z ločilom.").apply { alpha = 0.7f })
        AlertDialog.Builder(this)
            .setTitle("Predloga naslova")
            .setView(ScrollView(this).apply { addView(l) })
            .setPositiveButton("Shrani") { _, _ ->
                settings.teamName = team.text.toString().ifBlank { "Komen" }
                settings.tplTitle = t.text.toString().ifBlank { TitleBuilder.DEFAULT_TITLE }
                settings.tplDescription = dsc.text.toString()
                onSaved()
            }
            .setNeutralButton("Privzeto") { _, _ ->
                settings.tplTitle = TitleBuilder.DEFAULT_TITLE
                settings.tplDescription = TitleBuilder.DEFAULT_DESCRIPTION
                onSaved()
            }
            .setNegativeButton("Prekliči", null)
            .show()
    }

    private fun onCreated(id: String, title: String, warnings: List<String>) {
        val msg = buildString {
            append("Dogodek »$title« je ustvarjen.")
            if (warnings.isNotEmpty()) {
                append("\n\nNekaj nastavitev ni uspelo:\n")
                warnings.forEach { append("• $it\n") }
            }
            append("\nGa izberem za prenos?")
        }
        AlertDialog.Builder(this)
            .setTitle("Ustvarjeno")
            .setMessage(msg)
            .setPositiveButton("Izberi za prenos") { _, _ -> list.postDelayed({ selectEvent(id, title) }, 300) }
            .setNegativeButton("Ne zdaj", null)
            .show()
    }

    /** Slika → JPEG 1280×720 (16:9, obrezano na sredini), največ 2 MB (omejitev YouTuba). */
    private suspend fun loadThumbnail(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { dec, _, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val targetW = 1280
        val targetH = 720
        val scale = maxOf(targetW / src.width.toFloat(), targetH / src.height.toFloat())
        val scaled = Bitmap.createScaledBitmap(src, (src.width * scale).toInt().coerceAtLeast(targetW),
            (src.height * scale).toInt().coerceAtLeast(targetH), true)
        val x = (scaled.width - targetW) / 2
        val y = (scaled.height - targetH) / 2
        val cropped = Bitmap.createBitmap(scaled, x, y, targetW, targetH)
        var q = 92
        var bytes: ByteArray
        do {
            val out = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, q, out)
            bytes = out.toByteArray()
            q -= 8
        } while (bytes.size > 2_000_000 && q > 40)
        bytes
    }
}
