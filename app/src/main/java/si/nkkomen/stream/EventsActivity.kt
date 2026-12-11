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
    private val fmtDate = DateTimeFormatter.ofPattern("d. M. yyyy", slo)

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
        btn("Osveži") { refresh() }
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

    private fun updateInfo(extra: String? = null) {
        val sel = if (settings.eventId.isBlank()) "Izbran dogodek: — (ročni ključ iz Nastavitev)"
        else "Izbran dogodek: ${settings.eventTitle}"
        txtInfo.text = if (extra != null) "$sel\n$extra" else sel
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

    private fun refresh() = ytCall("Nalagam dogodke") { api -> loadEvents(api) }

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

        var start = LocalDateTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0)

        val opponent = EditText(this).apply { hint = "npr. NK Kras"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val title = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val desc = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
        }
        val btnWhen = Button(this)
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
        fun fill(tpl: String) = tpl
            .replace("{nasprotnik}", opponent.text.toString().trim().ifBlank { "…" })
            .replace("{datum}", start.format(fmtDate))
        fun refill() {
            programmatic = true
            if (!titleEdited) title.setText(fill(settings.tplTitle))
            if (!descEdited) desc.setText(fill(settings.tplDescription))
            programmatic = false
        }
        fun watcher(onEdit: () -> Unit) = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (!programmatic) onEdit() }
        }
        opponent.addTextChangedListener(watcher { refill() })
        title.addTextChangedListener(watcher { titleEdited = true })
        desc.addTextChangedListener(watcher { descEdited = true })

        fun updateWhen() { btnWhen.text = "Začetek: " + start.format(fmtDateTime) }
        btnWhen.setOnClickListener {
            DatePickerDialog(this, { _, y, m, day ->
                TimePickerDialog(this, { _, h, min ->
                    start = LocalDateTime.of(y, m + 1, day, h, min)
                    updateWhen(); refill()
                }, start.hour, start.minute, true).show()
            }, start.year, start.monthValue - 1, start.dayOfMonth).show()
        }
        updateWhen()
        refill()

        btnThumb.setOnClickListener {
            onThumbnailPicked = { uri ->
                thumbUri = uri
                btnThumb.text = if (uri != null) "Thumbnail: izbran ✓ (dotik za zamenjavo)" else "Izberi thumbnail (neobvezno)"
            }
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }

        form.addView(label("Nasprotnik")); form.addView(opponent)
        form.addView(label("Naslov")); form.addView(title)
        form.addView(label("Opis")); form.addView(desc)
        form.addView(btnWhen)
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
                playlist.setSelection(playlists.indexOfFirst { it.first == settings.tplPlaylist }.coerceAtLeast(0))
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
                if (opponent.text.isBlank() && title.text.contains("…")) {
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
