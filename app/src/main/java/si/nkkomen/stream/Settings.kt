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
const val YOUTUBE_RTMPS = "rtmps://a.rtmps.youtube.com:443/live2"

/** Izbire kakovosti posnetka v nastavitvah (indeks → pomen). */
const val REC_AUTO = -1   // eno stopnjo nad prenosom (ali enako, če je prenos že najvišji)
const val REC_SAME = -2   // enako kot prenos (skupni kodirnik)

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

    init {
        // Opuščeno: "naučena" točka telefota (bila je napačna pri hitrem zumiranju)
        if (p.contains("teleSwitch")) p.edit().remove("teleSwitch").apply()
    }

    val quality: Quality get() = QUALITIES[qualityIndex.coerceIn(0, QUALITIES.lastIndex)]

    /** Šifriran prenos (RTMPS) za YouTube strežnik. */
    var useRtmps: Boolean
        get() = p.getBoolean("rtmps", true)
        set(v) = p.edit().putBoolean("rtmps", v).apply()

    /** Lokalni rezervni posnetek med prenosom. */
    var recordEnabled: Boolean
        get() = p.getBoolean("record", true)
        set(v) = p.edit().putBoolean("record", v).apply()

    /** REC_AUTO, REC_SAME ali indeks v QUALITIES. */
    var recordChoice: Int
        get() = p.getInt("recQuality", REC_AUTO)
        set(v) = p.edit().putInt("recQuality", v).apply()

    val recordQuality: Quality
        get() = when (val c = recordChoice) {
            REC_AUTO -> QUALITIES[(qualityIndex.coerceIn(0, QUALITIES.lastIndex) + 1).coerceAtMost(QUALITIES.lastIndex)]
            REC_SAME -> quality
            else -> QUALITIES[c.coerceIn(0, QUALITIES.lastIndex)]
        }

    /** Strežnik, ki se dejansko uporabi (YouTube RTMP → RTMPS, če je vklopljeno). */
    val effectiveServer: String
        get() = when {
            useRtmps && server == YOUTUBE_RTMP -> YOUTUBE_RTMPS
            !useRtmps && server == YOUTUBE_RTMPS -> YOUTUBE_RTMP
            else -> server
        }

    // ---------------- YouTube dogodki (faza 3) ----------------

    private fun str(k: String, def: String) = p.getString(k, def)!!
    private fun putStr(k: String, v: String) = p.edit().putString(k, v).apply()

    /** Predloga za nove dogodke. {nasprotnik} in {datum} se zamenjata. */
    var tplTitle: String get() = str("tplTitle", "NK Komen – {nasprotnik}"); set(v) = putStr("tplTitle", v)
    var tplDescription: String
        get() = str("tplDesc", "Prenos tekme NK Komen – {nasprotnik} v živo ({datum}).")
        set(v) = putStr("tplDesc", v)
    var tplPrivacy: String get() = str("tplPrivacy", "public"); set(v) = putStr("tplPrivacy", v)
    var tplCategory: String get() = str("tplCategory", "17"); set(v) = putStr("tplCategory", v)
    var tplLatency: String get() = str("tplLatency", "normal"); set(v) = putStr("tplLatency", v)
    var tplTags: String get() = str("tplTags", "NK Komen, nogomet, Komen"); set(v) = putStr("tplTags", v)
    var tplPlaylist: String get() = str("tplPlaylist", ""); set(v) = putStr("tplPlaylist", v)
    var tplDvr: Boolean get() = p.getBoolean("tplDvr", true); set(v) = p.edit().putBoolean("tplDvr", v).apply()
    var tplKids: Boolean get() = p.getBoolean("tplKids", false); set(v) = p.edit().putBoolean("tplKids", v).apply()

    /** Pretok aplikacije na YouTubu (ustvarjen prek API). */
    var ytStreamId: String get() = str("ytStreamId", ""); set(v) = putStr("ytStreamId", v)
    var ytStreamKey: String get() = str("ytStreamKey", ""); set(v) = putStr("ytStreamKey", v)

    /** Izbran dogodek za prenos ("" = brez, uporabi ročni ključ). */
    var eventId: String get() = str("evId", ""); set(v) = putStr("evId", v)
    var eventTitle: String get() = str("evTitle", ""); set(v) = putStr("evTitle", v)

    fun clearEvent() { eventId = ""; eventTitle = "" }

    /** Ključ, ki se uporabi: pri izbranem dogodku ključ pretoka aplikacije, sicer ročni. */
    val activeKey: String get() = if (eventId.isNotBlank() && ytStreamKey.isNotBlank()) ytStreamKey else streamKey

    val url: String get() = if (activeKey.isBlank()) effectiveServer else "$effectiveServer/$activeKey"
}
