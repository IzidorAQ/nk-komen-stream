package si.nkkomen.stream

import android.content.Context

data class Quality(val label: String, val width: Int, val height: Int, val maxBitrate: Int)

val QUALITIES = listOf(
    Quality("720p", 1280, 720, 4_500_000),
    Quality("1080p", 1920, 1080, 9_000_000),
    Quality("1440p", 2560, 1440, 16_000_000),
    Quality("4K (2160p)", 3840, 2160, 30_000_000),
)

val FPS_OPTIONS = listOf(30, 60)

const val YOUTUBE_RTMP = "rtmp://a.rtmp.youtube.com/live2"

class Settings(context: Context) {
    private val p = context.getSharedPreferences("nastavitve", Context.MODE_PRIVATE)

    var server: String
        get() = p.getString("server", YOUTUBE_RTMP)!!
        set(v) = p.edit().putString("server", v.trim().trimEnd('/')).apply()

    var streamKey: String
        get() = p.getString("key", "")!!
        set(v) = p.edit().putString("key", v.trim()).apply()

    var qualityIndex: Int
        get() = p.getInt("quality", 1)
        set(v) = p.edit().putInt("quality", v).apply()

    var fps: Int
        get() = p.getInt("fps", 30)
        set(v) = p.edit().putInt("fps", v).apply()

    /** Občutljivost kolesa za zoom, 0–100 (več = hitrejši zoom na isti poteg). */
    var wheelSensitivity: Int
        get() = p.getInt("wheelSens", 50)
        set(v) = p.edit().putInt("wheelSens", v).apply()

    /** Koliko dp potega kolesa podvoji zoom (100 dp pri največji, 500 dp pri najmanjši občutljivosti). */
    val wheelDpPerDoubling: Float get() = 500f - wheelSensitivity.coerceIn(0, 100) * 4f

    var showDiagnostics: Boolean
        get() = p.getBoolean("diag", true)
        set(v) = p.edit().putBoolean("diag", v).apply()

    /** Opažena (naučena) točka preklopa na telefoto; 0 = še ni znana. */
    var teleSwitchRatio: Float
        get() = p.getFloat("teleSwitch", 0f)
        set(v) = p.edit().putFloat("teleSwitch", v).apply()

    val quality: Quality get() = QUALITIES[qualityIndex.coerceIn(0, QUALITIES.lastIndex)]

    val url: String get() = if (streamKey.isBlank()) server else "$server/$streamKey"
}
