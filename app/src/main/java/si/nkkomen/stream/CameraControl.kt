package si.nkkomen.stream

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Handler
import android.util.Log
import android.util.Range
import com.pedro.library.base.Camera2Base
import kotlin.math.abs
import kotlin.math.max

/**
 * Neposreden nadzor nad Camera2 sejo, ki jo odpre RootEncoder.
 *
 * RootEncoder (2.5.5) ne posreduje rezultatov zajema (CaptureResult), zato do njegove
 * seje in CaptureRequest.Builderja pridemo z refleksijo in ponovni "repeating request"
 * pošljemo z lastnim CaptureCallback. Tako vidimo aktivno fizično kamero, dejanski
 * zoom ratio, stanje AF ipd. Ves zoom gre skozi ta razred (ne skozi camera.setZoom),
 * da knjižnica ne prepiše našega callbacka.
 */
class CameraControl(context: Context, private val camera: Camera2Base) {

    enum class Lens(val label: String) { WIDE("ŠIROKA"), MAIN("GLAVNA"), TELE("TELE"), UNKNOWN("?") }

    data class PhysicalInfo(
        val id: String,
        val focalMm: Float,
        val fovRatio: Float,          // koliko "x" (glede na logični 1x) ta leča snema brez digitalnega zooma
        val minFocusDistanceM: Float, // najmanjša razdalja ostrenja v metrih (∞ = fiksen fokus)
        var lens: Lens = Lens.UNKNOWN,
    )

    /** Zadnje stanje iz CaptureResult (bere se na glavni niti). */
    data class State(
        val activePhysicalId: String?,
        val zoomRatio: Float,
        val afMode: Int?,
        val afState: Int?,
        val focusDistanceDiopter: Float?,
        val iso: Int?,
        val exposureNs: Long?,
        val frame: Long,
    )

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    var logicalId: String? = null
        private set
    var zoomRange: Range<Float> = Range(1f, 1f)
        private set
    val physical = LinkedHashMap<String, PhysicalInfo>()

    /** Izračunana točka, kjer telefoto snema brez digitalnega zooma (iz goriščnic). */
    var teleNativeRatio: Float? = null
        private set

    @Volatile var state: State? = null
        private set
    @Volatile var lastError: String? = null
        private set

    /** Klicano na niti kamere ob spremembi aktivne fizične kamere: (staraId, novaId, zoomRatio). */
    var onActivePhysicalChanged: ((String?, String?, Float) -> Unit)? = null

    private var attachedSession: CameraCaptureSession? = null
    private var requestedZoom = 1f
    private var lastActiveId: String? = null
    @Volatile private var refocusPending = false
    @Volatile private var refocusDeadline = 0L
    private val mainHandler = Handler(android.os.Looper.getMainLooper())

    // ---------------- Refleksija ----------------

    private fun apiManager(): Any? = runCatching {
        val f = Camera2Base::class.java.getDeclaredField("cameraManager")
        f.isAccessible = true
        f.get(camera)
    }.getOrNull()

    private fun field(obj: Any, name: String): Any? = runCatching {
        val f = obj.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.get(obj)
    }.getOrNull()

    private fun session(): CameraCaptureSession? = apiManager()?.let { field(it, "cameraCaptureSession") as? CameraCaptureSession }
    private fun builder(): CaptureRequest.Builder? = apiManager()?.let { field(it, "builderInputSurface") as? CaptureRequest.Builder }
    private fun handler(): Handler? = apiManager()?.let { field(it, "cameraHandler") as? Handler }

    val isAvailable: Boolean get() = session() != null && builder() != null

    // ---------------- Opis kamer ----------------

    /** V logcat izpiše vse kamere in pripravi podatke o fizičnih lečah logične kamere [id]. */
    fun inspect(id: String) {
        logicalId = id
        physical.clear()
        teleNativeRatio = null
        for (cid in manager.cameraIdList) logCamera(cid, "")

        val ch = manager.getCameraCharacteristics(id)
        zoomRange = ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, 1f)
        // Logična kamera ima lahko več goriščnic (vse leče), zato je NE uporabimo kot referenco 1x.
        // 1x = glavna leča = fizična kamera z največjim senzorjem.
        class Raw(val id: String, val focal: Float, val fov: Float, val area: Float, val minDiopter: Float)
        val raws = ArrayList<Raw>()
        for (pid in ch.physicalCameraIds) {
            val pch = runCatching { manager.getCameraCharacteristics(pid) }.getOrNull() ?: continue
            logCamera(pid, "  (fizična od $id) ")
            val f = pch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
            val pf = fovFactor(pch) ?: continue
            val size = pch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: continue
            raws += Raw(pid, f, pf, size.width * size.height,
                pch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f)
        }
        val ref = raws.maxByOrNull { it.area }?.fov ?: fovFactor(ch) ?: return
        for (r in raws) {
            physical[r.id] = PhysicalInfo(
                id = r.id,
                focalMm = r.focal,
                fovRatio = ref / r.fov,
                minFocusDistanceM = if (r.minDiopter > 0f) 1f / r.minDiopter else Float.POSITIVE_INFINITY,
            )
        }
        // Razvrsti leče po kotu: najožja = TELE, najbližje 1x = GLAVNA, < 0,8x = ŠIROKA
        val list = physical.values.sortedBy { it.fovRatio }
        val main = list.minByOrNull { abs(it.fovRatio - 1f) }
        for (p in list) {
            p.lens = when {
                p === main -> Lens.MAIN
                p.fovRatio < 0.8f -> Lens.WIDE
                p.fovRatio > 1.5f && p === list.last() -> Lens.TELE
                else -> Lens.UNKNOWN
            }
        }
        teleNativeRatio = list.lastOrNull()?.takeIf { it.lens == Lens.TELE }?.fovRatio
        for (p in list) {
            Log.i(TAG, String.format("Leča %s: %s, f=%.2f mm, ≈%.2fx, min. ostrenje %.2f m",
                p.id, p.lens.label, p.focalMm, p.fovRatio, p.minFocusDistanceM))
        }
        Log.i(TAG, "Logična $id: CONTROL_ZOOM_RATIO_RANGE=$zoomRange, izračunan telefoto ≈ $teleNativeRatio x")
    }

    /** Širina vidnega polja ∝ (efektivna širina senzorja) / goriščnica. */
    private fun fovFactor(ch: CameraCharacteristics): Float? {
        val f = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val size = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val pixels = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val w = if (active != null && pixels != null && pixels.width > 0) {
            size.width * active.width() / pixels.width.toFloat()
        } else size.width
        return w / f
    }

    private fun logCamera(id: String, prefix: String) {
        runCatching {
            val ch = manager.getCameraCharacteristics(id)
            val facing = when (ch.get(CameraCharacteristics.LENS_FACING)) {
                CameraMetadata.LENS_FACING_BACK -> "zadaj"
                CameraMetadata.LENS_FACING_FRONT -> "spredaj"
                else -> "zunanja"
            }
            val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList() ?: emptyList()
            val logical = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
            Log.i(TAG, "${prefix}Kamera $id ($facing)" +
                (if (logical) " LOGIČNA, fizične=${ch.physicalCameraIds}" else "") +
                ", goriščnice=${ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList()}" +
                ", senzor=${ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)} mm" +
                ", aktivno=${ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)}" +
                ", piksli=${ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)}" +
                ", ZOOM_RATIO_RANGE=${ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)}" +
                ", maxDigital=${ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)}" +
                ", minFokus=${ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)} dpt" +
                ", AF=${ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList()}" +
                ", OIS=${ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList()}" +
                ", nivo=${ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}")
        }.onFailure { Log.w(TAG, "Kamera $id: ${it.message}") }
    }

    fun lensOf(physicalId: String?): Lens = physical[physicalId]?.lens ?: Lens.UNKNOWN

    // ---------------- Zahteve ----------------

    /**
     * Pripne naš callback na trenutno sejo, če je to nova seja (npr. po ponovnem zagonu predogleda).
     * Vrne true, če je seja na voljo.
     */
    fun ensureAttached(): Boolean {
        val s = session() ?: return false
        if (s !== attachedSession) {
            attachedSession = s
            lastActiveId = null
            Log.i(TAG, "Pripenjam callback na novo sejo kamere")
            setZoom(requestedZoom)
        }
        return true
    }

    fun detach() {
        attachedSession = null
        state = null
        lastActiveId = null
    }

    fun setZoom(ratio: Float) {
        requestedZoom = ratio
        val s = session() ?: return
        val b = builder() ?: return
        try {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            s.setRepeatingRequest(b.build(), callback, handler())
            attachedSession = s
            lastError = null
        } catch (e: Exception) {
            lastError = e.message
            Log.e(TAG, "setZoom $ratio", e)
        }
    }

    /**
     * Ponovno ostrenje: enkraten AF trigger START, po zaklepu (ali 2 s) pa CANCEL,
     * da se neprekinjen AF nadaljuje.
     */
    fun refocus() {
        val s = session() ?: return
        val b = builder() ?: return
        try {
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            s.capture(b.build(), callback, handler())
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            refocusPending = true
            refocusDeadline = System.currentTimeMillis() + 2000
            Log.i(TAG, "Ponovno ostrenje (AF trigger START)")
        } catch (e: Exception) {
            Log.e(TAG, "refocus", e)
        }
    }

    private fun finishRefocus() {
        val s = session() ?: return
        val b = builder() ?: return
        try {
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            s.capture(b.build(), callback, handler())
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
        } catch (e: Exception) {
            Log.e(TAG, "refocus cancel", e)
        }
    }

    private val callback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val active = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            val ratio = result.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: requestedZoom
            val af = result.get(CaptureResult.CONTROL_AF_STATE)
            state = State(
                activePhysicalId = active,
                zoomRatio = ratio,
                afMode = result.get(CaptureResult.CONTROL_AF_MODE),
                afState = af,
                focusDistanceDiopter = result.get(CaptureResult.LENS_FOCUS_DISTANCE),
                iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
                exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                frame = result.frameNumber,
            )
            if (active != lastActiveId) {
                val old = lastActiveId
                lastActiveId = active
                Log.i(TAG, String.format("Aktivna fizična kamera: %s → %s (%s) pri zoomu %.3f",
                    old, active, lensOf(active).label, ratio))
                onActivePhysicalChanged?.invoke(old, active, ratio)
            }
            if (refocusPending) {
                val locked = af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                if (locked || System.currentTimeMillis() > refocusDeadline) {
                    refocusPending = false
                    Log.i(TAG, "Ostrenje končano: ${afStateName(af)}")
                    mainHandler.post { finishRefocus() }
                }
            }
        }
    }

    companion object {
        const val TAG = "NKKamera"

        fun afStateName(s: Int?) = when (s) {
            CaptureResult.CONTROL_AF_STATE_INACTIVE -> "NEAKTIVEN"
            CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> "IŠČE"
            CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> "OSTRO"
            CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> "IŠČE (sprožen)"
            CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> "OSTRO (zaklenjeno)"
            CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> "NI OSTRO (zaklenjeno)"
            CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED -> "NI OSTRO"
            null -> "—"
            else -> "?$s"
        }

        fun afModeName(m: Int?) = when (m) {
            CaptureResult.CONTROL_AF_MODE_OFF -> "OFF"
            CaptureResult.CONTROL_AF_MODE_AUTO -> "AUTO"
            CaptureResult.CONTROL_AF_MODE_CONTINUOUS_VIDEO -> "CONT_VIDEO"
            CaptureResult.CONTROL_AF_MODE_CONTINUOUS_PICTURE -> "CONT_PICTURE"
            CaptureResult.CONTROL_AF_MODE_MACRO -> "MACRO"
            CaptureResult.CONTROL_AF_MODE_EDOF -> "EDOF"
            null -> "—"
            else -> "?$m"
        }

        fun diopterToMeters(d: Float?): String = when {
            d == null -> "—"
            d <= 0.001f -> "∞"
            else -> String.format("%.1f m", max(0f, 1f / d))
        }
    }
}
