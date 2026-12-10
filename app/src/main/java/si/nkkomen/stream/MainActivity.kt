package si.nkkomen.stream

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.SystemClock
import android.text.InputType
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
import kotlin.math.floor
import kotlin.math.pow

class MainActivity : AppCompatActivity(), ConnectChecker, SurfaceHolder.Callback {

    private lateinit var settings: Settings
    private lateinit var glView: OpenGlView
    private lateinit var camera: RtmpCamera2
    private lateinit var zoom: SmoothZoom
    private lateinit var txtStatus: TextView
    private lateinit var txtZoom: TextView
    private lateinit var btnStream: Button
    private lateinit var txtDiag: TextView
    private lateinit var zoomWheel: ZoomWheel
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var cam: CameraControl
    private var vibrator: Vibrator? = null

    private val main = Handler(Looper.getMainLooper())
    private var bitrateAdapter: BitrateAdapter? = null

    /** Ali uporabnik želi oddajati (true tudi med ponovnim povezovanjem). */
    private var wantStream = false
    private var surfaceReady = false

    /** Ali gumb 5x išče točko preklopa na telefoto (prvič, ko še ni naučena). */
    private var teleSearch = false
    private var teleSearchLimit = 0f
    private var lastAppliedZoom = 1f
    private var zoomingIn = false
    private var wheelAtLimit = false
    private var lastTickMs = 0L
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
        zoomWheel = findViewById(R.id.zoomWheel)
        vibrator = getSystemService(Vibrator::class.java)

        camera = RtmpCamera2(glView, this)
        glView.holder.addCallback(this)
        cam = CameraControl(this, camera)
        cam.onActivePhysicalChanged = { old, new, ratio -> main.post { onLensChanged(old, new, ratio) } }

        zoom = SmoothZoom(
            apply = { level -> applyZoom(level) },
            onChanged = { updateZoomLabel() },
        )

        setupZoomButtons()
        setupWheel()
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
    }

    override fun onDestroy() {
        main.removeCallbacks(diagTick)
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
        val videoOk = camera.prepareVideo(q.width, q.height, settings.fps, q.maxBitrate, 2, 0)
        val audioOk = camera.prepareAudio(128 * 1024, 48000, true)
        if (!videoOk || !audioOk) {
            status("Telefon ne podpira ${q.label} @ ${settings.fps} fps", error = true)
        }
        return videoOk && audioOk
    }

    private fun startPreview() {
        if (!hasPermissions() || camera.isOnPreview()) return
        if (prepareEncoders()) {
            camera.startPreview()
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
        if (camera.isStreaming()) {
            wantStream = false
            camera.stopStream()
        }
        if (camera.isOnPreview()) camera.stopPreview()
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
    }

    /** Vsak zoom gre skozi CameraControl (z našim callbackom); rezerva je knjižnica. */
    private fun applyZoom(level: Float) {
        if (level != lastAppliedZoom) zoomingIn = level > lastAppliedZoom
        lastAppliedZoom = level
        if (cam.ensureAttached()) cam.setZoom(level) else runCatching { camera.setZoom(level) }
    }

    /** Cilj gumba 5x: naučena točka preklopa, sicer izračunana iz goriščnic. */
    private fun teleTarget(): Float {
        val native = cam.teleNativeRatio
        val learned = settings.teleSwitchRatio
        val t = when {
            learned > 0f && native != null -> maxOf(learned, native * 0.98f)
            learned > 0f -> learned
            native != null -> native
            else -> 5f
        }
        return t.coerceIn(zoom.min, zoom.max)
    }

    private fun activeLens(): CameraControl.Lens = cam.lensOf(cam.state?.activePhysicalId)

    private fun setupZoomButtons() {
        findViewById<TextView>(R.id.btnZoom1).setOnClickListener {
            teleSearch = false
            zoom.animateTo(1f)
        }
        findViewById<TextView>(R.id.btnZoom5).setOnClickListener {
            teleSearch = false
            zoom.animateTo(teleTarget()) { onTeleTargetReached() }
        }
        txtDiag.setOnClickListener {
            cam.refocus()
            Toast.makeText(this, "Ostrim ...", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onTeleTargetReached() {
        when {
            activeLens() == CameraControl.Lens.TELE -> main.postDelayed({ cam.refocus() }, 150)
            cam.teleNativeRatio != null -> {
                // Telefoto se še ni vklopil: počasi zumiraj naprej, dokler ga kamera ne izbere
                teleSearch = true
                teleSearchLimit = (cam.teleNativeRatio!! * 1.15f).coerceAtMost(zoom.max)
                main.postDelayed(teleSearchStep, 250)
            }
        }
    }

    private val teleSearchStep = object : Runnable {
        override fun run() {
            if (!teleSearch) return
            if (activeLens() == CameraControl.Lens.TELE) { teleSearch = false; return }
            if (zoom.current >= teleSearchLimit) {
                teleSearch = false
                status("Telefoto se ni vklopil do ${fmt(teleSearchLimit, 2)}x (šibka svetloba ali preblizu?)", error = true)
                return
            }
            zoom.setImmediate(zoom.current * 1.005f)
            main.postDelayed(this, 120)
        }
    }

    private fun onLensChanged(old: String?, new: String?, ratio: Float) {
        val newLens = cam.lensOf(new)
        if (newLens == CameraControl.Lens.TELE && old != null && cam.lensOf(old) != CameraControl.Lens.TELE) {
            // Pri zumiranju navzgor si zapomni najnižji ratio, pri katerem kamera preklopi na telefoto
            val learned = settings.teleSwitchRatio
            if (zoomingIn && (learned <= 0f || ratio < learned)) {
                settings.teleSwitchRatio = ratio
                android.util.Log.i(CameraControl.TAG, "Naučena točka preklopa na telefoto: $ratio")
            }
            if (teleSearch) {
                teleSearch = false
                zoom.stop()
            }
            main.postDelayed({ cam.refocus() }, 150)
        }
        updateZoomLabel()
    }

    private fun setupWheel() {
        zoomWheel.onTouchStart = {
            teleSearch = false
            zoom.stop()
            wheelAtLimit = false
        }
        zoomWheel.onSpin = { dyPx -> onWheel(dyPx) }
    }

    private fun onWheel(dyPx: Float) {
        val dp = dyPx / resources.displayMetrics.density
        val old = zoom.current
        val want = old * 2f.pow(dp / settings.wheelDpPerDoubling)
        val clamped = want.coerceIn(zoom.min, zoom.max)
        if (want != clamped) {
            if (!wheelAtLimit) { wheelAtLimit = true; hapticBounce() }
        } else {
            wheelAtLimit = false
        }
        if (clamped != old) {
            zoom.setImmediate(clamped)
            detentHaptics(old, clamped)
        }
    }

    /** Rahel klik ob vsakih 0,1x, močnejši ob 1x in točki telefota. */
    private fun detentHaptics(a: Float, b: Float) {
        val now = SystemClock.uptimeMillis()
        for (p in listOf(1f, teleTarget())) {
            if ((a < p) != (b < p)) { hapticStrong(); lastTickMs = now; return }
        }
        if (floor(a * 10f + 1e-4f) != floor(b * 10f + 1e-4f) && now - lastTickMs >= 35) {
            hapticTick(); lastTickMs = now
        }
    }

    private fun vibrate(effect: VibrationEffect) {
        runCatching { vibrator?.takeIf { it.hasVibrator() }?.vibrate(effect) }
    }

    private fun hapticTick() = vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
    private fun hapticStrong() = vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
    private fun hapticBounce() {
        val v = vibrator ?: return
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            v.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD)) {
            vibrate(VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.5f).compose())
        } else {
            vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
        }
    }

    private fun fmt(v: Float, decimals: Int) = String.format(slo, "%.${decimals}f", v)

    private fun updateZoomLabel() {
        val lens = activeLens()
        txtZoom.text = if (lens == CameraControl.Lens.UNKNOWN) "${fmt(zoom.current, 1)}x"
        else "${fmt(zoom.current, 1)}x · ${lens.label}"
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
        val learned = settings.teleSwitchRatio
        txtDiag.text = buildString {
            append("Kamera: log. ${cam.logicalId ?: "?"} → fiz. ${st.activePhysicalId ?: "?"} ${lens.label}")
            phys?.let { append(" (f ${fmt(it.focalMm, 1)} mm, ≈${fmt(it.fovRatio, 2)}x)") }
            append("\nZoom: zahtevan ${fmt(zoom.current, 2)}x · rezultat ${fmt(st.zoomRatio, 2)}x")
            append(" · razpon ${fmt(zoom.min, 2)}–${fmt(zoom.max, 1)}x")
            append("\nAF: ${CameraControl.afModeName(st.afMode)} · ${CameraControl.afStateName(st.afState)}")
            append(" · fokus ${CameraControl.diopterToMeters(st.focusDistanceDiopter)} (min $minFocus)")
            append("\nSvetloba: ISO ${st.iso ?: "—"} · $exp")
            append("\nTele: izračunano ${cam.teleNativeRatio?.let { fmt(it, 2) + "x" } ?: "—"}")
            append(" · naučeno ${if (learned > 0f) fmt(learned, 2) + "x" else "—"}")
            append(" · cilj 5x = ${fmt(teleTarget(), 2)}x")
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
        if (settings.streamKey.isBlank() && settings.server == YOUTUBE_RTMP) {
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
        status("Povezujem ...")
        updateStreamButton()
    }

    private fun stopStream() {
        wantStream = false
        if (camera.isStreaming()) camera.stopStream()
        status("Prenos ustavljen")
        updateStreamButton()
        main.postDelayed({ if (surfaceReady) startPreview() }, 300)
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
        status("● V ŽIVO  ${settings.quality.label}")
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

        layout.addView(label("Strežnik (RTMP)"))
        layout.addView(server)
        layout.addView(label("YouTube stream ključ (YouTube Studio → Ustvari → Prenos v živo)"))
        layout.addView(key)
        layout.addView(label("Kakovost"))
        layout.addView(quality)
        layout.addView(label("Sličice na sekundo"))
        layout.addView(fps)

        val wheelSens = SeekBar(this).apply { max = 100; progress = settings.wheelSensitivity }
        layout.addView(label("Občutljivost kolesa za zoom (levo = počasneje, desno = hitreje)"))
        layout.addView(wheelSens)
        val diag = CheckBox(this).apply {
            text = "Diagnostika kamere na zaslonu"
            isChecked = settings.showDiagnostics
        }
        layout.addView(diag)
        val learned = settings.teleSwitchRatio
        val resetTele = CheckBox(this).apply {
            text = "Pozabi naučeno točko telefota" + if (learned > 0f) " (${fmt(learned, 2)}x)" else " (še ni naučena)"
            isEnabled = learned > 0f
        }
        layout.addView(resetTele)

        AlertDialog.Builder(this)
            .setTitle("Nastavitve prenosa")
            .setView(android.widget.ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Shrani") { _, _ ->
                settings.server = server.text.toString().ifBlank { YOUTUBE_RTMP }
                settings.streamKey = key.text.toString()
                settings.qualityIndex = quality.selectedItemPosition
                settings.fps = FPS_OPTIONS[fps.selectedItemPosition]
                settings.wheelSensitivity = wheelSens.progress
                settings.showDiagnostics = diag.isChecked
                if (resetTele.isChecked) settings.teleSwitchRatio = 0f
                if (wantStream) {
                    Toast.makeText(this, "Kakovost se spremeni ob naslednjem prenosu.", Toast.LENGTH_LONG).show()
                } else if (surfaceReady) {
                    restartPreview()
                }
            }
            .setNegativeButton("Prekliči", null)
            .show()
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
