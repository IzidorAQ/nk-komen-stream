package si.nkkomen.stream

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import com.pedro.library.base.Camera2Base
import com.pedro.library.base.recording.RecordController
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lokalni rezervni posnetek (MP4) v Galerijo: Movies/NK Komen.
 * Ena datoteka na prenos; datoteka je med snemanjem "pending" in se v Galeriji
 * pokaže šele po pravilnem koncu.
 */
class Recorder(private val context: Context) {

    private var uri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var startedAt = 0L

    /** Kliče se iz niti kodirnika; prebere se na glavni niti. */
    @Volatile var lastError: String? = null
        private set
    @Volatile var writing = false
        private set

    val isActive: Boolean get() = pfd != null
    val elapsedMs: Long get() = if (isActive) SystemClock.elapsedRealtime() - startedAt else 0L
    var fileName: String? = null
        private set

    private val listener = object : RecordController.Listener {
        override fun onStatusChange(status: RecordController.Status) {
            writing = status == RecordController.Status.RECORDING
            Log.i(TAG, "Snemanje: $status")
        }
        override fun onError(e: Exception) {
            lastError = e.message ?: e.javaClass.simpleName
            Log.e(TAG, "Napaka pri snemanju", e)
        }
        override fun onNewBitrate(bitrate: Long) {}
    }

    /** Začne snemanje (kamera mora že kodirati, npr. po startStream). */
    fun start(camera: Camera2Base): Boolean {
        if (isActive) return true
        lastError = null
        val name = "NK_Komen_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/NK Komen")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val u = runCatching {
            resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        }.getOrNull()
        if (u == null) {
            lastError = "Ne morem ustvariti datoteke"
            return false
        }
        return try {
            val fd = resolver.openFileDescriptor(u, "rw") ?: throw IllegalStateException("Ni opisnika datoteke")
            camera.startRecord(fd.fileDescriptor, listener)
            uri = u
            pfd = fd
            fileName = name
            startedAt = SystemClock.elapsedRealtime()
            Log.i(TAG, "Snemam v Movies/NK Komen/$name")
            true
        } catch (e: Exception) {
            Log.e(TAG, "startRecord", e)
            lastError = e.message ?: e.javaClass.simpleName
            runCatching { resolver.delete(u, null, null) }
            false
        }
    }

    /** Ustavi snemanje in datoteko objavi v Galeriji (prazno datoteko izbriše). */
    fun stop(camera: Camera2Base) {
        val fd = pfd ?: return
        val u = uri
        runCatching { camera.stopRecord() }.onFailure { Log.e(TAG, "stopRecord", it) }
        val size = runCatching { fd.statSize }.getOrDefault(0L)
        runCatching { fd.close() }
        pfd = null
        uri = null
        writing = false
        if (u != null) {
            val resolver = context.contentResolver
            if (size <= 0L) {
                runCatching { resolver.delete(u, null, null) }
                Log.w(TAG, "Prazen posnetek izbrisan")
            } else {
                val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                runCatching { resolver.update(u, v, null, null) }
                Log.i(TAG, "Posnetek shranjen: $fileName (${size / 1_000_000} MB)")
            }
        }
    }

    companion object { const val TAG = "NKSnemanje" }
}
