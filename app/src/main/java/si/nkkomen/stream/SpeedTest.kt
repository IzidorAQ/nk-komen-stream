package si.nkkomen.stream

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Meritev hitrosti nalaganja. Kot prenos v živo uporablja eno samo povezavo. Pošilja naključne
 * podatke na javni merilni strežnik Cloudflare (speed.cloudflare.com), ne na YouTube.
 */
object SpeedTest {
    private const val HOST = "speed.cloudflare.com"
    private const val PORT = 443
    private const val PING = "https://$HOST/__down?bytes=0"
    /** Majhen medpomnilnik: velik bi počasno povezavo pokazal kot sunke in premore. */
    private const val SEND_BUFFER = 256 * 1024
    private const val WARMUP_S = 3
    private const val MEASURE_S = 9
    /** Več za noben prenos ni potrebno; omejitev varuje prenos podatkov (največ ~75 MB). */
    const val CAP_MBPS = 50
    private const val REQUEST_BYTES = 50_000_000

    data class Result(val samples: List<Double>, val pingMs: Int?, val usedMb: Int) {
        val average: Double get() = samples.average()
        /** Hitrost, ki jo povezava drži tudi v slabših trenutkih (najslabše 3 zaporedne sekunde). */
        val stable: Double get() = samples.windowed(3).minOfOrNull { it.average() } ?: average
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
        @Volatile private var socket: Socket? = null

        init { thread(isDaemon = true, name = "merjenje") { loop() } }

        private fun loop() {
            val chunk = Random.nextBytes(16 * 1024)
            val start = System.nanoTime()
            var errors = 0
            while (!stopped) {
                try {
                    val status = connect().use { c ->
                        val out = c.getOutputStream()
                        out.write(("POST /__up HTTP/1.1\r\nHost: $HOST\r\nContent-Type: application/octet-stream\r\n" +
                            "Content-Length: $REQUEST_BYTES\r\nConnection: close\r\n\r\n").toByteArray())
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
                        if (stopped) return
                        out.flush()
                        c.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrNull(1)
                    }
                    if (status != "200") {
                        failed = IOException("Merilni strežnik je meritev zavrnil ($status). Poskusi čez nekaj minut.")
                        return
                    }
                    errors = 0
                } catch (e: Exception) {
                    if (stopped) return
                    if (++errors >= 3) {
                        failed = IOException("Povezava z merilnim strežnikom ni uspela (${e.message}).", e)
                        return
                    }
                    Thread.sleep(300)
                }
            }
        }

        private fun connect(): Socket {
            val raw = Socket()
            socket = raw
            raw.sendBufferSize = SEND_BUFFER
            raw.soTimeout = 10_000
            raw.connect(InetSocketAddress(HOST, PORT), 5000)
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, HOST, PORT, true) as SSLSocket
            // Brez tega goli SSLSocket ne preveri, ali potrdilo pripada strežniku
            ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            ssl.startHandshake()
            return ssl
        }

        fun stop() {
            stopped = true
            runCatching { socket?.close() }
        }
    }
}
