package si.nkkomen.stream

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Meritev hitrosti nalaganja. Kot prenos v živo uporablja eno samo povezavo. Pošilja naključne
 * podatke na javni merilni strežnik Cloudflare (speed.cloudflare.com), ne na YouTube.
 */
object SpeedTest {
    private const val UP = "https://speed.cloudflare.com/__up"
    private const val PING = "https://speed.cloudflare.com/__down?bytes=0"
    private const val WARMUP_S = 3
    private const val MEASURE_S = 9
    /** Več za noben prenos ni potrebno; omejitev varuje prenos podatkov (največ ~75 MB). */
    const val CAP_MBPS = 50
    private const val REQUEST_BYTES = 50_000_000

    data class Result(val samples: List<Double>, val pingMs: Int?, val usedMb: Int) {
        val average: Double get() = samples.average()
        /** Hitrost, ki jo povezava drži tudi v slabših trenutkih (povprečje 2. in 3. najslabše sekunde). */
        val stable: Double get() = samples.sorted().let { if (it.size >= 3) (it[1] + it[2]) / 2 else it.first() }
    }

    enum class Level { OK, WEAK, BAD }

    data class Advice(val qualityIndex: Int, val fps: Int, val level: Level)

    /** Potrebna stabilna hitrost: bitrate slike + 30 % rezerve + zvok. */
    fun needed(q: Quality): Double = q.maxBitrate / 1e6 * 1.3 + 0.15

    fun advise(stable: Double): Advice {
        val i = QUALITIES.indexOfLast { stable >= needed(it) }
        if (i < 0) return Advice(0, 30, if (stable >= 3.0) Level.WEAK else Level.BAD)
        // 60 sličic le z veliko rezerve; 4K pri 60 telefon preveč segreje
        val fps = if (stable >= 2 * QUALITIES[i].maxBitrate / 1e6 && QUALITIES[i].height < 2160) 60 else 30
        return Advice(i, fps, Level.OK)
    }

    fun networkName(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val c = cm.getNetworkCapabilities(cm.activeNetwork ?: return null) ?: return null
        return when {
            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobilni podatki"
            c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "kabel"
            else -> "drugo omrežje"
        }
    }

    /** [onProgress] dobi delež (0–1) in trenutno hitrost v Mb/s; kliče se na niti IO. */
    suspend fun run(onProgress: (Float, Double) -> Unit): Result = withContext(Dispatchers.IO) {
        val ping = ping()
        val up = Uploader()
        try {
            val samples = ArrayList<Double>()
            var last = 0L
            var t = System.nanoTime()
            for (s in 1..WARMUP_S + MEASURE_S) {
                delay(1000)
                val now = System.nanoTime()
                val sent = up.sent.get()
                val mbps = (sent - last) * 8 / 1e6 / ((now - t) / 1e9)
                last = sent; t = now
                up.failed?.let { throw it }
                if (s > WARMUP_S) samples += mbps
                onProgress(s / (WARMUP_S + MEASURE_S).toFloat(), mbps)
            }
            if (samples.sum() == 0.0) throw IOException("Podatki ne potujejo – preveri povezavo.")
            Result(samples, ping, (last / 1_000_000).toInt())
        } finally {
            up.stop()
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 5000
        readTimeout = 5000
        useCaches = false
    }

    /** Mediana odzivnosti (prva zahteva vključuje vzpostavitev povezave, zato se izpusti). */
    private fun ping(): Int? = runCatching {
        (0..4).map {
            val t = System.nanoTime()
            open(PING).run { inputStream.use { s -> s.readBytes() } }
            ((System.nanoTime() - t) / 1_000_000).toInt()
        }.drop(1).sorted()[2]
    }.getOrNull()

    /** Pošilja na svoji niti: ob izpadu lahko zapis obvisi, zato nanj nihče ne čaka. */
    private class Uploader {
        val sent = AtomicLong()
        @Volatile var failed: IOException? = null
        @Volatile private var stopped = false
        @Volatile private var conn: HttpURLConnection? = null

        init { thread(isDaemon = true, name = "merjenje") { loop() } }

        private fun loop() {
            val chunk = Random.nextBytes(16 * 1024)
            val start = System.nanoTime()
            var errors = 0
            while (!stopped) {
                try {
                    val c = open(UP).also { conn = it }
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/octet-stream")
                    c.setFixedLengthStreamingMode(REQUEST_BYTES)
                    c.outputStream.use { out ->
                        var left = REQUEST_BYTES
                        while (left > 0 && !stopped) {
                            val n = minOf(left, chunk.size)
                            out.write(chunk, 0, n)
                            left -= n
                            // Ne hitreje od CAP_MBPS
                            val due = sent.addAndGet(n.toLong()) * 8000 / CAP_MBPS   // ns
                            val ahead = (due - (System.nanoTime() - start)) / 1_000_000
                            if (ahead > 5) Thread.sleep(ahead)
                        }
                    }
                    if (c.responseCode != 200) {
                        failed = IOException("Merilni strežnik je meritev zavrnil (${c.responseCode}). Poskusi čez nekaj minut.")
                        return
                    }
                    errors = 0
                } catch (e: Exception) {
                    if (stopped) return
                    if (++errors >= 3) {
                        failed = IOException(e.message ?: "Povezava z merilnim strežnikom ni uspela.", e)
                        return
                    }
                    Thread.sleep(300)
                }
            }
        }

        fun stop() {
            stopped = true
            runCatching { conn?.disconnect() }
        }
    }
}
