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

class MainActivity : AppCompatActivity(), ConnectChecker, SurfaceHolder.Callback {

    private lateinit var settings: Settings
    private lateinit var glView: OpenGlView
    private lateinit var camera: RtmpCamera2
    private lateinit var zoom: SmoothZoom
    private lateinit var txtStatus: TextView
    private lateinit var txtZoom: TextView
    private lateinit var btnStream: Button
    private lateinit var zoomBar: LinearLayout
    private lateinit var scaleDetector: ScaleGestureDetector

    private val main = Handler(Looper.getMainLooper())
    private var bitrateAdapter: BitrateAdapter? = null

    /** Ali uporabnik želi oddajati (true tudi med ponovnim povezovanjem). */
    private var wantStream = false
    private var surfaceReady = false

    private val zoomPresets = listOf(0.5f, 1f, 2f, 3f, 5f)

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
        zoomBar = findViewById(R.id.zoomBar)

        camera = RtmpCamera2(glView, this)
        glView.holder.addCallback(this)

        zoom = SmoothZoom(
            apply = { level -> runCatching { camera.setZoom(level) } },
            onChanged = { level -> txtZoom.text = String.format(Locale.US, "%.1fx", level) },
        )

        setupZoomButtons()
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
        if (camera.isStreaming()) {
            wantStream = false
            camera.stopStream()
        }
        if (camera.isOnPreview()) camera.stopPreview()
        updateStreamButton()
    }

    // ---------------- Zoom ----------------

    private fun refreshZoomRange() {
        val range = runCatching { camera.getZoomRange() }.getOrNull() ?: return
        zoom.setRange(range.lower, range.upper)
        zoom.setImmediate(1f.coerceIn(range.lower, range.upper))
        for (i in 0 until zoomBar.childCount) {
            val b = zoomBar.getChildAt(i)
            val v = zoomPresets[i]
            val ok = v >= range.lower - 0.01f && v <= range.upper + 0.01f
            b.isEnabled = ok
            b.alpha = if (ok) 1f else 0.3f
        }
    }

    private fun setupZoomButtons() {
        val size = (64 * resources.displayMetrics.density).toInt()
        val margin = (6 * resources.displayMetrics.density).toInt()
        for (v in zoomPresets) {
            val b = Button(this).apply {
                text = if (v < 1f) ".5x" else "${v.toInt()}x"
                setTextColor(Color.WHITE)
                textSize = 16f
                setBackgroundResource(R.drawable.btn_zoom)
                gravity = Gravity.CENTER
                setOnClickListener { zoom.animateTo(v) }
            }
            zoomBar.addView(b, LinearLayout.LayoutParams(size, size).apply { setMargins(0, margin, 0, margin) })
        }
    }

    private fun setupPinch() {
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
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

        AlertDialog.Builder(this)
            .setTitle("Nastavitve prenosa")
            .setView(android.widget.ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Shrani") { _, _ ->
                settings.server = server.text.toString().ifBlank { YOUTUBE_RTMP }
                settings.streamKey = key.text.toString()
                settings.qualityIndex = quality.selectedItemPosition
                settings.fps = FPS_OPTIONS[fps.selectedItemPosition]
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
