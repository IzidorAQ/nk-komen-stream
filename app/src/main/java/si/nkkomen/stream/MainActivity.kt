package si.nkkomen.stream

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SurfaceHolder
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.pedro.common.ConnectChecker
import com.pedro.library.rtmp.RtmpCamera2
import com.pedro.library.util.BitrateAdapter
import com.pedro.library.view.OpenGlView
import java.util.Locale
import android.media.MediaRecorder
import com.pedro.encoder.TimestampMode
import androidx.activity.addCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Pixel 10 Pro (XL) pri dobri svetlobi preklopi na telefoto pri 4,8x (izmerjeno). */
private const val PIXEL10_TELE = 4.83f

class MainActivity : AppCompatActivity(), ConnectChecker, SurfaceHolder.Callback {

    private lateinit var settings: Settings
    private lateinit var glView: OpenGlView
    private lateinit var camera: RtmpCamera2
    private lateinit var zoom: SmoothZoom
    private lateinit var txtStatus: TextView
    private lateinit var txtZoom: TextView
    private lateinit var btnStream: Button
    private lateinit var txtDiag: TextView
    private lateinit var txtHealth: TextView
    private lateinit var recorder: Recorder
    private lateinit var health: Health
    private lateinit var ytAuth: YouTubeAuth
    private lateinit var btnEvents: Button
    private lateinit var match: MatchSource
    private lateinit var overlay: OverlayController
    private lateinit var matchUi: MatchUi
    private val pickOverlayImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) matchUi.addImage(uri)
    }
    /** Kakovost posnetka, ki je dejansko pripravljena (lahko pade na kakovost prenosa). */
    private var preparedRecordQuality: Quality? = null
    private var lastThermal = 0
    private lateinit var zoomRocker: ZoomRocker
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var cam: CameraControl

    private val main = Handler(Looper.getMainLooper())
    private var bitrateAdapter: BitrateAdapter? = null

    /** Ali uporabnik želi oddajati (true tudi med ponovnim povezovanjem). */
    private var wantStream = false
    private var surfaceReady = false

    /** Ali po gumbu 5x čakamo na preverjanje, ali je kamera preklopila na telefoto. */
    private var teleSearch = false
    /** Zadnji opažen preklop leče (za diagnostiko), npr. "GLAVNA→TELE pri 4,92x ↑". */
    private var lastSwitchText: String? = null
    private var lastAppliedZoom = 1f
    private var zoomingIn = false
    private val slo = Locale.forLanguageTag("sl-SI")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        hideSystemBars()

        settings = Settings(this)
        glView = findViewById(R.id.surfaceView)
        txtStatus = findViewById(R.id.txtStatus)
        txtZoom = findViewById(R.id.txtZoom)
        btnStream = findViewById(R.id.btnStream)
        txtDiag = findViewById(R.id.txtDiag)
        txtHealth = findViewById(R.id.txtHealth)
        recorder = Recorder(this)
        health = Health(this)
        ytAuth = YouTubeAuth(this)
        btnEvents = findViewById(R.id.btnEvents)
        btnEvents.setOnClickListener {
            if (wantStream) Toast.makeText(this, "Dogodek zamenjaš, ko prenos ustaviš.", Toast.LENGTH_SHORT).show()
            else startActivity(android.content.Intent(this, EventsActivity::class.java))
        }
        zoomRocker = findViewById(R.id.zoomRocker)

        camera = RtmpCamera2(glView, this)
        glView.holder.addCallback(this)
        cam = CameraControl(this, camera)
        cam.onActivePhysicalChanged = { old, new, ratio -> main.post { onLensChanged(old, new, ratio) } }

        zoom = SmoothZoom(
            apply = { level -> applyZoom(level) },
            onChanged = { updateZoomLabel() },
        )

        match = MatchSource(settings)
        overlay = OverlayController(this, glView, settings, match)
        matchUi = MatchUi(
            this, settings, match, overlay,
            applyOverlay = { if (camera.isOnPreview()) overlay.attach(settings.quality) },
            isStreaming = { wantStream },
            pickImage = {
                pickOverlayImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
        )
        onBackPressedDispatcher.addCallback(this) {
            if (matchUi.isEditing) matchUi.closeEditor()
            else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
        }

        setupZoomButtons()
        setupRocker()
        setupPinch()
        setupZoomSpeed()

        btnStream.setOnClickListener { if (wantStream) stopStream() else startStream() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { showSettings() }

        if (!hasPermissions()) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1
            )
        }
        if (settings.streamKey.isBlank()) showSettings()
        main.post(diagTick)
        main.post(healthTick)
    }

    override fun onDestroy() {
        main.removeCallbacks(diagTick)
        main.removeCallbacks(healthTick)
        overlay.release()
        super.onDestroy()
    }

    // ---------------- Kamera / predogled ----------------

    private fun hasPermissions() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPermissions()) {
            if (surfaceReady) startPreview()
        } else {
            Toast.makeText(this, "Brez dovoljenja za kamero in mikrofon aplikacija ne deluje.", Toast.LENGTH_LONG).show()
        }
    }

    private fun prepareEncoders(): Boolean {
        val q = settings.quality
        val r = if (settings.recordEnabled) settings.recordQuality else q
        var videoOk = camera.prepareVideo(
            q.width, q.height, settings.fps, q.maxBitrate, 2, 0, -1, -1,
            r.width, r.height, r.maxBitrate,
        )
        preparedRecordQuality = r
        if (!videoOk && r != q) {
            // Drugi kodirnik ni uspel – posnetek v isti kakovosti kot prenos
            videoOk = camera.prepareVideo(q.width, q.height, settings.fps, q.maxBitrate, 2, 0)
            preparedRecordQuality = q
            if (videoOk) Toast.makeText(this,
                "Posnetek ${r.label} ni mogoč – snemam v ${q.label} (kot prenos)", Toast.LENGTH_LONG).show()
        }
        // Zvok: mikrofon za video (CAMCORDER); časovni žigi iz števila vzorcev namesto ure,
        // da ni lukenj/prekrivanj med paketi (pokanje). Nastavljivo zaradi diagnostike.
        camera.setTimestampMode(TimestampMode.CLOCK, if (settings.audioBufferTs) TimestampMode.BUFFER else TimestampMode.CLOCK)
        val audioOk = camera.prepareAudio(MediaRecorder.AudioSource.CAMCORDER, 128 * 1024, 48000, true, false, false)
        if (!videoOk || !audioOk) {
            status("Telefon ne podpira ${q.label} @ ${settings.fps} fps", error = true)
        }
        return videoOk && audioOk
    }

    private fun startRecordingIfEnabled() {
        if (!settings.recordEnabled || recorder.isActive) return
        if (!recorder.start(camera)) {
            Toast.makeText(this, "Snemanje ni uspelo: ${recorder.lastError}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopRecording() {
        if (!recorder.isActive) return
        val name = recorder.fileName
        recorder.stop(camera)
        Toast.makeText(this, "Posnetek shranjen: Movies/NK Komen/$name", Toast.LENGTH_LONG).show()
    }

    private fun startPreview() {
        if (!hasPermissions() || camera.isOnPreview()) return
        if (prepareEncoders()) {
            camera.startPreview()
            overlay.attach(settings.quality)
            main.postDelayed({ refreshZoomRange() }, 300)
            status("Predogled: ${settings.quality.label} @ ${settings.fps} fps")
        }
    }

    private fun restartPreview() {
        if (camera.isStreaming()) return
        if (camera.isOnPreview()) camera.stopPreview()
        startPreview()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = true
        startPreview()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        zoom.stop()
        teleSearch = false
        cam.detach()
        wantStream = false
        stopRecording()
        if (camera.isStreaming()) camera.stopStream()
        if (camera.isOnPreview()) camera.stopPreview()
        overlay.detach()
        updateStreamButton()
    }

    // ---------------- Zoom ----------------

    private fun refreshZoomRange() {
        runCatching { cam.inspect(camera.getCurrentCameraId()) }
            .onFailure { android.util.Log.e(CameraControl.TAG, "inspect", it) }
        var range = cam.zoomRange
        if (range.lower >= range.upper) range = runCatching { camera.getZoomRange() }.getOrNull() ?: return
        zoom.setRange(range.lower, range.upper)
        cam.ensureAttached()
        zoom.setImmediate(1f.coerceIn(range.lower, range.upper))
        updateTeleButton()
    }

    /** Vsak zoom gre skozi CameraControl (z našim callbackom); rezerva je knjižnica. */
    private fun applyZoom(level: Float) {
        if (level != lastAppliedZoom) zoomingIn = level > lastAppliedZoom
        lastAppliedZoom = level
        if (cam.ensureAttached()) cam.setZoom(level) else runCatching { camera.setZoom(level) }
    }

    /** Cilj gumba 5x: točka, kjer telefoto snema brez digitalnega zooma (iz goriščnic). */
    /** Cilj gumba 5x: izmerjena točka preklopa na telefoto (Pixel 10 Pro XL, dobra svetloba). */
    private fun teleTarget(): Float = (settings.teleTarget.takeIf { it > 0f } ?: autoTeleTarget()).coerceIn(zoom.min, zoom.max)

    /** Privzeta točka za ta telefon: izmerjena za Pixel 10 Pro, sicer izračunana iz leč, sicer 5x. */
    private fun autoTeleTarget(): Float = when {
        android.os.Build.MODEL.contains("Pixel 10 Pro", ignoreCase = true) -> PIXEL10_TELE
        else -> cam.teleNativeRatio?.let { kotlin.math.round(it * 100f) / 100f } ?: 5f
    }

    /** Gumb telefota: napis zaokrožen (4,83 → »5x«, 3,0 → »3x«, 2,6 → »2,6x«). */
    private fun teleLabel(): String {
        val v = teleTarget()
        val r = kotlin.math.round(v)
        return if (kotlin.math.abs(v - r) < 0.25f) "${r.toInt()}x" else "${fmt(v, 1)}x"
    }

    private fun updateTeleButton() {
        for (b in teleButtons) b.text = teleLabel()
    }

    private val teleButtons = ArrayList<TextView>()

    /** Vrednost iz nastavitev: "T" = telefoto (null), sicer število (vejica ali pika). */
    private fun parsePresets(text: String): List<Float?> =
        text.split(Regex("[\\s;]+")).map { it.trim().removeSuffix("x").removeSuffix("X") }
            .filter { it.isNotEmpty() }
            .map<String, Float?> { t ->
                if (t.equals("T", true) || t.equals("TELE", true)) null   // telefoto
                else t.replace(',', '.').toFloatOrNull()?.takeIf { it > 0f } ?: Float.NaN
            }
            .filter { it == null || !it.isNaN() }   // neveljavne vrednosti izpusti

    /** Zgradi gumbe nad in pod drsnikom iz nastavitev. */
    private fun buildPresetButtons() {
        teleButtons.clear()
        val d = resources.displayMetrics.density
        fun fill(containerId: Int, spec: String) {
            val box = findViewById<LinearLayout>(containerId)
            box.removeAllViews()
            for (v in parsePresets(spec)) {
                val b = TextView(this).apply {
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    textSize = 17f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setBackgroundResource(R.drawable.btn_preset)
                    isClickable = true
                    text = if (v == null) teleLabel() else "${fmtPreset(v)}x"
                    setOnClickListener {
                        teleSearch = false
                        if (v == null) zoom.animateTo(teleTarget()) { onTeleTargetReached() }
                        else zoom.animateTo(v)
                    }
                }
                if (v == null) teleButtons += b
                box.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46 * d).toInt())
                    .apply { setMargins((4 * d).toInt(), (3 * d).toInt(), (4 * d).toInt(), (3 * d).toInt()) })
            }
        }
        fill(R.id.zoomTop, settings.zoomPresetsTop)
        fill(R.id.zoomBottom, settings.zoomPresetsBottom)
    }

    /** 2 → "2", 1.8 → "1,8", 1.25 → "1,25". */
    private fun fmtPreset(v: Float): String {
        val r2 = kotlin.math.round(v * 100f) / 100f
        return when {
            r2 == kotlin.math.round(r2) -> r2.toInt().toString()
            kotlin.math.round(r2 * 10f) / 10f == r2 -> fmt(r2, 1)
            else -> fmt(r2, 2)
        }
    }

    private fun activeLens(): CameraControl.Lens = cam.lensOf(cam.state?.activePhysicalId)

    private fun setupZoomButtons() {
        buildPresetButtons()
        txtDiag.setOnClickListener {
            cam.refocus()
            Toast.makeText(this, "Ostrim ...", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onTeleTargetReached() {
        if (activeLens() == CameraControl.Lens.TELE) {
            main.postDelayed({ cam.refocus() }, 150)
            return
        }
        // Kamera včasih preklopi z zamikom – počakaj, nato le obvesti (zoom ostane na cilju)
        teleSearch = true
        main.postDelayed(teleCheck, 700)
    }

    /** V šibki svetlobi kamera pri 4,83x ostane na glavni leči (preklopi šele pri ~9x). */
    private val teleCheck = Runnable {
        if (!teleSearch) return@Runnable
        teleSearch = false
        if (activeLens() != CameraControl.Lens.TELE) {
            Toast.makeText(this, "TELE ni na voljo (šibka svetloba) – glavna leča, ${fmt(zoom.current, 2)}x",
                Toast.LENGTH_LONG).show()
        }
    }

    private fun onLensChanged(old: String?, new: String?, ratio: Float) {
        val newLens = cam.lensOf(new)
        if (old != null) {
            lastSwitchText = "${cam.lensOf(old).label}→${newLens.label} pri ${fmt(ratio, 2)}x ${if (zoomingIn) "↑" else "↓"}"
        }
        if (newLens == CameraControl.Lens.TELE && old != null && cam.lensOf(old) != CameraControl.Lens.TELE) {
            teleSearch = false
            main.postDelayed({ cam.refocus() }, 150)
        }
        updateZoomLabel()
    }

    private fun setupRocker() {
        zoomRocker.onTouchStart = {
            teleSearch = false
            zoom.stop()
        }
        // Ob spustu pride odmik 0: zoom se ustavi takoj
        zoomRocker.onDeflection = { d -> zoom.setVelocity(rockerSpeed(d)) }
    }

    /**
     * Odmik → hitrost (podvojitve/s). Ob sredini majhen mrtvi pas, nato kubično naraščanje
     * (fino blizu sredine): na robu drsnika = nastavljena največja hitrost.
     * Čez rob (na gumbih) hitrost raste še linearno do 2,5× največje.
     */
    private fun rockerSpeed(d: Float): Float {
        val dead = 0.04f
        val a = kotlin.math.abs(d)
        if (a < dead) return 0f
        val max = settings.rockerMaxSpeed
        val speed = if (a <= 1f) {
            val e = (a - dead) / (1f - dead)
            max * e * e * e
        } else {
            max * (1f + 1.5f * (a - 1f) / (ZoomRocker.MAX_DEFLECTION - 1f))
        }
        return Math.signum(d) * speed
    }

    private fun fmt(v: Float, decimals: Int) = String.format(slo, "%.${decimals}f", v)

    private fun updateZoomLabel() {
        val lens = activeLens()
        txtZoom.text = if (lens == CameraControl.Lens.UNKNOWN) "${fmt(zoom.current, 1)}x"
        else "${fmt(zoom.current, 1)}x · ${lens.label}"
    }

    /** Baterija, temperatura, snemanje in prostor – vsako sekundo. */
    private val healthTick = object : Runnable {
        override fun run() {
            updateHealth()
            matchUi.refresh()
            main.postDelayed(this, 1000)
        }
    }

    private fun updateHealth() {
        val h = runCatching { health.read() }.getOrNull() ?: return
        var worst = Health.Level.OK
        fun bump(l: Health.Level) { if (l.ordinal > worst.ordinal) worst = l }

        val parts = ArrayList<String>()
        h.batteryPct?.let { pct ->
            parts += "Baterija $pct %" + if (h.charging) " (polni)" else ""
            if (!h.charging) bump(if (pct <= 10) Health.Level.BAD else if (pct <= 20) Health.Level.WARN else Health.Level.OK)
        }
        h.batteryTempC?.let { t ->
            parts += "${fmt(t, 1)} °C"
            bump(if (t >= 45f) Health.Level.BAD else if (t >= 41f) Health.Level.WARN else Health.Level.OK)
        }
        parts += "toplota: ${Health.thermalName(h.thermalStatus)}"
        bump(Health.thermalLevel(h.thermalStatus))
        if (h.thermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE && lastThermal < android.os.PowerManager.THERMAL_STATUS_SEVERE) {
            Toast.makeText(this, "Telefon je pregret – zmanjšaj kakovost, umakni ga s sonca ali ohladi.", Toast.LENGTH_LONG).show()
        }
        lastThermal = h.thermalStatus

        val rec = preparedRecordQuality ?: settings.recordQuality
        if (recorder.isActive) {
            val sec = recorder.elapsedMs / 1000
            val t = if (sec >= 3600) String.format(Locale.US, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
            else String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60)
            parts += "● REC $t (${rec.label})" + if (recorder.lastError != null) " NAPAKA" else ""
            if (recorder.lastError != null) bump(Health.Level.BAD)
        } else if (!settings.recordEnabled) {
            parts += "snemanje izklopljeno"
        }
        if (h.freeBytes >= 0) {
            // Ocena preostalega časa snemanja (video + zvok)
            val bytesPerHour = (rec.maxBitrate + 128_000L) / 8 * 3600
            val hours = h.freeBytes.toDouble() / bytesPerHour
            parts += "prosto ${h.freeBytes / 1_000_000_000} GB ≈ ${fmt(hours.toFloat(), 1)} h"
            if (settings.recordEnabled) bump(if (hours < 0.5) Health.Level.BAD else if (hours < 2) Health.Level.WARN else Health.Level.OK)
        }
        txtHealth.text = parts.joinToString("  ·  ")
        txtHealth.setTextColor(when (worst) {
            Health.Level.OK -> Color.WHITE
            Health.Level.WARN -> Color.parseColor("#FFB74D")
            Health.Level.BAD -> Color.parseColor("#FF5252")
        })
    }

    /** Osvežuje prikaz leče/diagnostike in pripne callback na novo sejo kamere. */
    private val diagTick = object : Runnable {
        override fun run() {
            if (surfaceReady) cam.ensureAttached()
            updateZoomLabel()
            updateDiagnostics()
            main.postDelayed(this, 200)
        }
    }

    private fun updateDiagnostics() {
        if (!settings.showDiagnostics) {
            txtDiag.visibility = android.view.View.GONE
            return
        }
        txtDiag.visibility = android.view.View.VISIBLE
        val st = cam.state
        if (st == null) {
            txtDiag.text = "Diagnostika: čakam na kamero ..." + (cam.lastError?.let { "\n$it" } ?: "")
            return
        }
        val phys = cam.physical[st.activePhysicalId]
        val lens = cam.lensOf(st.activePhysicalId)
        val exp = st.exposureNs?.let { if (it > 0) "1/${(1_000_000_000.0 / it).toInt()} s" else "—" } ?: "—"
        val minFocus = phys?.minFocusDistanceM?.let { if (it.isInfinite()) "fiksen" else "${fmt(it, 2)} m" } ?: "—"
        txtDiag.text = buildString {
            append("Kamera: log. ${cam.logicalId ?: "?"} → fiz. ${st.activePhysicalId ?: "?"} ${lens.label}")
            phys?.let { append(" (f ${fmt(it.focalMm, 1)} mm, ≈${fmt(it.fovRatio, 2)}x)") }
            append("\nZoom: zahtevan ${fmt(zoom.current, 2)}x · rezultat ${fmt(st.zoomRatio, 2)}x")
            append(" · razpon ${fmt(zoom.min, 2)}–${fmt(zoom.max, 1)}x")
            append("\nAF: ${CameraControl.afModeName(st.afMode)} · ${CameraControl.afStateName(st.afState)}")
            append(" · fokus ${CameraControl.diopterToMeters(st.focusDistanceDiopter)} (min $minFocus)")
            append("\nSvetloba: ISO ${st.iso ?: "—"} · $exp")
            append("\nTele: izračunano ${cam.teleNativeRatio?.let { fmt(it, 2) + "x" } ?: "—"}")
            append(" · cilj gumba = ${fmt(teleTarget(), 2)}x" + if (settings.teleTarget > 0f) " (ročno)" else " (samodejno)")
            if (cam.physical.isNotEmpty()) {
                append("\nLeče: " + cam.physical.values.sortedBy { it.fovRatio }
                    .joinToString(" · ") { "${it.lens.label} ${fmt(it.fovRatio, 2)}x" })
            }
            append("\nZadnji preklop: ${lastSwitchText ?: "—"}")
            append("\n(dotik = ponovno izostri)")
        }
    }

    private fun setupPinch() {
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                teleSearch = false
                zoom.stop()
                return true
            }
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom.setImmediate(zoom.current * detector.scaleFactor)
                return true
            }
        })
        glView.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }

    private fun setupZoomSpeed() {
        val seek = findViewById<SeekBar>(R.id.seekZoomSpeed)
        fun apply(p: Int) {
            // 0 → zelo počasi (0,1 podvojitve/s), 100 → hitro (2 podvojitvi/s)
            zoom.doublingsPerSecond = 0.1f + (p / 100f) * 1.9f
        }
        apply(seek.progress)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) = apply(p)
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }

    // ---------------- Oddajanje ----------------

    private fun startStream() {
        if (settings.activeKey.isBlank() && (settings.server == YOUTUBE_RTMP || settings.server == YOUTUBE_RTMPS)) {
            showSettings(); return
        }
        if (!camera.isOnPreview()) startPreview()
        if (!camera.isRecording() && !prepareEncoders()) return

        bitrateAdapter = BitrateAdapter(object : BitrateAdapter.Listener {
            override fun onBitrateAdapted(bitrate: Int) {
                camera.setVideoBitrateOnFly(bitrate)
            }
        }).apply { setMaxBitrate(settings.quality.maxBitrate) }

        // Praktično neskončno ponovnih poskusov – prenos naj ne odneha sam
        camera.getStreamClient().setReTries(1_000_000)
        wantStream = true
        camera.startStream(settings.url)
        startRecordingIfEnabled()
        status("Povezujem ...")
        updateStreamButton()
    }

    private fun stopStream() {
        wantStream = false
        stopRecording()
        if (camera.isStreaming()) camera.stopStream()
        status("Prenos ustavljen")
        updateStreamButton()
        main.postDelayed({ if (surfaceReady) startPreview() }, 300)
        if (settings.eventId.isNotBlank()) askCompleteEvent()
    }

    /** Samodejna ustavitev je izklopljena, zato dogodek na YouTubu zaključimo sami. */
    private fun askCompleteEvent() {
        val id = settings.eventId
        val title = settings.eventTitle
        AlertDialog.Builder(this)
            .setTitle("Končaj dogodek na YouTubu?")
            .setMessage("»$title«\n\nČe izbereš »Samo prekini«, dogodek ostane odprt in lahko prenos nadaljuješ.")
            .setPositiveButton("Končaj dogodek") { _, _ ->
                lifecycleScope.launch {
                    try {
                        YouTubeApi(ytAuth.token()).completeBroadcast(id)
                        if (settings.eventId == id) settings.clearEvent()
                        updateEventButton()
                        Toast.makeText(this@MainActivity, "Dogodek »$title« je zaključen.", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Dogodka ni bilo mogoče zaključiti")
                            .setMessage((e.message ?: e.toString()) + "\n\nZaključi ga ročno v YouTube Studiu.")
                            .setPositiveButton("V redu", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("Samo prekini", null)
            .show()
    }

    private fun updateEventButton() {
        btnEvents.text = if (settings.eventId.isBlank()) "Dogodek: —" else "▶ ${settings.eventTitle}"
    }

    override fun onResume() {
        super.onResume()
        updateEventButton()
        if (match.syncEvent()) {
            Toast.makeText(this, "Grafika še kaže prejšnjo tekmo. Za novo: Več → Nova tekma.", Toast.LENGTH_LONG).show()
        }
        match.startPolling(lifecycleScope)
        matchUi.refresh()
    }

    override fun onStop() {
        match.stopPolling()
        super.onStop()
    }

    private fun updateStreamButton() {
        if (wantStream) {
            btnStream.text = "USTAVI"
            btnStream.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#C62828"))
        } else {
            btnStream.text = "ZAČNI PRENOS"
            btnStream.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#2E7D32"))
        }
    }

    override fun onConnectionStarted(url: String) {}

    override fun onConnectionSuccess() = runOnUiThread {
        status("● V ŽIVO  ${settings.quality.label}" + if (settings.url.startsWith("rtmps")) "  🔒" else "")
    }

    override fun onConnectionFailed(reason: String) {
        runOnUiThread {
            if (wantStream && camera.getStreamClient().reTry(3000, reason)) {
                status("Povezava prekinjena – ponovno povezujem ... ($reason)", error = true)
            } else if (wantStream) {
                // Če knjižnica odneha, poskusimo znova od začetka čez 5 s
                status("Povezava ni uspela – nov poskus čez 5 s", error = true)
                camera.stopStream()
                main.postDelayed({ if (wantStream) { wantStream = false; startStream() } }, 5000)
            } else {
                status("Povezava ni uspela: $reason", error = true)
                stopRecording()
                camera.stopStream()
                updateStreamButton()
            }
        }
    }

    override fun onNewBitrate(bitrate: Long) {
        bitrateAdapter?.adaptBitrate(bitrate, camera.getStreamClient().hasCongestion())
        runOnUiThread {
            if (wantStream && camera.isStreaming()) {
                status(String.format(Locale.US, "● V ŽIVO  %s  %.1f Mbps", settings.quality.label, bitrate / 1_000_000.0))
            }
        }
    }

    override fun onDisconnect() = runOnUiThread {
        if (!wantStream) status("Prekinjeno")
    }

    override fun onAuthError() = runOnUiThread {
        status("Napaka pri avtentikaciji – preveri ključ", error = true)
    }

    override fun onAuthSuccess() {}

    // ---------------- Nastavitve ----------------

    private fun showSettings() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, pad / 2, 0, 0) }

        val server = EditText(this).apply {
            setText(settings.server)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val key = EditText(this).apply {
            setText(settings.streamKey)
            hint = "xxxx-xxxx-xxxx-xxxx-xxxx"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val quality = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, QUALITIES.map { it.label })
            setSelection(settings.qualityIndex)
        }
        val fps = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, FPS_OPTIONS.map { "$it fps" })
            setSelection(FPS_OPTIONS.indexOf(settings.fps).coerceAtLeast(0))
        }

        layout.addView(Button(this).apply {
            text = "Preveri internet in priporoči kakovost"
            isAllCaps = false
            setOnClickListener {
                showSpeedTest { a ->
                    quality.setSelection(a.qualityIndex)
                    fps.setSelection(FPS_OPTIONS.indexOf(a.fps).coerceAtLeast(0))
                    Toast.makeText(context, "Izbrano: ${QUALITIES[a.qualityIndex].label}, ${a.fps} fps. Potrdi s »Shrani«.", Toast.LENGTH_LONG).show()
                }
            }
        })
        layout.addView(label("Strežnik (RTMP)"))
        layout.addView(server)
        layout.addView(label("YouTube stream ključ (YouTube Studio → Ustvari → Prenos v živo)"))
        layout.addView(key)
        layout.addView(label("Kakovost"))
        layout.addView(quality)
        layout.addView(label("Sličice na sekundo"))
        layout.addView(fps)

        val rtmps = CheckBox(this).apply {
            text = "Šifrirana povezava (RTMPS) za YouTube"
            isChecked = settings.useRtmps
        }
        layout.addView(rtmps)

        val record = CheckBox(this).apply {
            text = "Lokalni rezervni posnetek med prenosom (Galerija → Movies/NK Komen)"
            isChecked = settings.recordEnabled
        }
        layout.addView(record)
        val recOptions = listOf("Samodejno (stopnjo višje od prenosa)", "Enako kot prenos") +
            QUALITIES.map { "${it.label} (${it.maxBitrate / 1_000_000} Mbps)" }
        val recQuality = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, recOptions)
            setSelection(when (val c = settings.recordChoice) { REC_AUTO -> 0; REC_SAME -> 1; else -> c + 2 })
        }
        layout.addView(label("Kakovost posnetka"))
        layout.addView(recQuality)

        val wheelSens = SeekBar(this).apply { max = 100; progress = settings.wheelSensitivity }
        layout.addView(label("Največja hitrost drsnika za zoom (levo = počasneje, desno = hitreje)"))
        layout.addView(wheelSens)
        val autoTele = autoTeleTarget()
        val teleEdit = EditText(this).apply {
            hint = "samodejno (${fmt(autoTele, 2)})"
            inputType = InputType.TYPE_CLASS_TEXT
            if (settings.teleTarget > 0f) setText(fmt(settings.teleTarget, 2))
        }
        val teleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(teleEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(context).apply {
                text = "Trenutni zoom (${fmt(zoom.current, 2)}x)"
                isAllCaps = false
                setOnClickListener { teleEdit.setText(fmt(zoom.current, 2)) }
            })
        }
        layout.addView(label("Gumb 5x – točka telefota na tem telefonu (prazno = samodejno). " +
            "Počasi zumiraj, dokler se ne pokaže TELE, in pritisni »Trenutni zoom«."))
        layout.addView(teleRow)
        val presetsTop = EditText(this).apply { setText(settings.zoomPresetsTop); inputType = InputType.TYPE_CLASS_TEXT }
        val presetsBottom = EditText(this).apply { setText(settings.zoomPresetsBottom); inputType = InputType.TYPE_CLASS_TEXT }
        layout.addView(label("Gumbi za zoom NAD drsnikom (od zgoraj navzdol, ločeni s presledkom; T = telefoto)"))
        layout.addView(presetsTop)
        layout.addView(label("Gumbi za zoom POD drsnikom (od zgoraj navzdol)"))
        layout.addView(presetsBottom)
        val audioTs = CheckBox(this).apply {
            text = "Gladek zvok (časovni žigi iz vzorcev) – izklopi, če zvok zamuja za sliko"
            isChecked = settings.audioBufferTs
        }
        layout.addView(audioTs)
        val diag = CheckBox(this).apply {
            text = "Diagnostika kamere na zaslonu"
            isChecked = settings.showDiagnostics
        }
        layout.addView(diag)

        AlertDialog.Builder(this)
            .setTitle("Nastavitve prenosa")
            .setView(android.widget.ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Shrani") { _, _ ->
                settings.server = server.text.toString().ifBlank { YOUTUBE_RTMP }.let { if (it == YOUTUBE_RTMPS) YOUTUBE_RTMP else it }
                settings.streamKey = key.text.toString()
                settings.qualityIndex = quality.selectedItemPosition
                settings.fps = FPS_OPTIONS[fps.selectedItemPosition]
                settings.useRtmps = rtmps.isChecked
                settings.recordEnabled = record.isChecked
                settings.recordChoice = when (val i = recQuality.selectedItemPosition) { 0 -> REC_AUTO; 1 -> REC_SAME; else -> i - 2 }
                settings.wheelSensitivity = wheelSens.progress
                settings.showDiagnostics = diag.isChecked
                settings.teleTarget = teleEdit.text.toString().trim().replace(',', '.').toFloatOrNull()
                    ?.takeIf { it > 0f } ?: 0f
                settings.audioBufferTs = audioTs.isChecked
                settings.zoomPresetsTop = presetsTop.text.toString()
                settings.zoomPresetsBottom = presetsBottom.text.toString()
                buildPresetButtons()
                if (wantStream) {
                    Toast.makeText(this, "Kakovost se spremeni ob naslednjem prenosu.", Toast.LENGTH_LONG).show()
                } else if (surfaceReady) {
                    restartPreview()
                }
            }
            .setNegativeButton("Prekliči", null)
            .show()
    }

    // ---------------- Preizkus povezave ----------------

    private fun showSpeedTest(onApply: (SpeedTest.Advice) -> Unit) {
        if (wantStream) {
            Toast.makeText(this, "Med prenosom ne – meritev bi mu vzela povezavo.", Toast.LENGTH_LONG).show()
            return
        }
        val net = SpeedTest.networkName(this)
        if (net == null) {
            Toast.makeText(this, "Ni internetne povezave.", Toast.LENGTH_LONG).show()
            return
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val info = TextView(this).apply {
            textSize = 17f
            text = "Povezava: $net\n\nMeritev traja približno 15 sekund in porabi do 75 MB podatkov. " +
                "Naredi jo na mestu snemanja, najbolje malo pred tekmo."
        }
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = android.view.View.INVISIBLE
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Preizkus internetne povezave")
            .setView(android.widget.ScrollView(this).apply {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, pad / 2, pad, 0)
                    addView(info)
                    addView(bar)
                })
            })
            .setPositiveButton("Začni", null)
            .setNegativeButton("Zapri", null)
            .setCancelable(false)
            .create()
        dialog.show()
        val action = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        var job: kotlinx.coroutines.Job? = null
        dialog.setOnDismissListener { job?.cancel() }

        fun start() {
            action.isEnabled = false
            bar.progress = 0
            bar.visibility = android.view.View.VISIBLE
            info.text = "Merim ($net) ..."
            job = lifecycleScope.launch {
                try {
                    val r = SpeedTest.run { part, mbps ->
                        runOnUiThread {
                            if (job?.isActive == true) {
                                bar.progress = (part * 100).toInt()
                                info.text = "Merim ($net) ...\n\nNalaganje: ${fmt(mbps.toFloat(), 1)} Mb/s"
                            }
                        }
                    }
                    val a = SpeedTest.advise(r.stable)
                    info.text = speedText(net, r, a)
                    if (a.level == SpeedTest.Level.BAD) {
                        action.text = "Ponovi"
                    } else {
                        action.text = "Uporabi priporočilo"
                        action.setOnClickListener { onApply(a); dialog.dismiss() }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    info.text = "Meritev ni uspela: ${e.message}\n\nPreveri povezavo in poskusi znova."
                    action.text = "Ponovi"
                }
                bar.visibility = android.view.View.INVISIBLE
                action.isEnabled = true
            }
        }
        action.setOnClickListener { start() }
    }

    private fun speedText(net: String, r: SpeedTest.Result, a: SpeedTest.Advice): String {
        fun mb(v: Double) = if (v >= SpeedTest.CAP_MBPS * 0.95) "${SpeedTest.CAP_MBPS} ali več" else fmt(v.toFloat(), 1)
        val q = QUALITIES[a.qualityIndex]
        val now = settings.quality
        return buildString {
            append(when (a.level) {
                SpeedTest.Level.OK -> "✓ Priporočilo: ${q.label}, ${a.fps} fps"
                SpeedTest.Level.WEAK -> "⚠ Šibka povezava: ${q.label}, ${a.fps} fps. Slika bo občasno slabša, možne so prekinitve."
                SpeedTest.Level.BAD -> "✗ Povezava je prešibka za zanesljiv prenos. Poskusi drugo omrežje ali drugo mesto."
            })
            append("\n\nNalaganje: stabilno ${mb(r.stable)} Mb/s, povprečje ${mb(r.average)} Mb/s")
            append("\nPovezava: $net")
            r.pingMs?.let { append(" · odzivnost $it ms") }
            append(" · porabljeno ${r.usedMb} MB")
            if (r.stable < r.average * 0.6) append("\n⚠ Hitrost močno niha – izberi raje stopnjo nižje.")
            append("\n\nTrenutno nastavljeno: ${now.label} (potrebuje ${fmt(SpeedTest.needed(now).toFloat(), 1)} Mb/s) – ")
            append(if (r.stable >= SpeedTest.needed(now)) "ustreza." else "prezahtevno za to povezavo.")
            append("\n\nOb polnem igrišču je mobilno omrežje lahko počasnejše kot med meritvijo.")
        }
    }

    // ---------------- Pomožno ----------------

    private fun status(text: String, error: Boolean = false) {
        txtStatus.text = text
        txtStatus.setTextColor(if (error) Color.parseColor("#FF8A80") else Color.WHITE)
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}
