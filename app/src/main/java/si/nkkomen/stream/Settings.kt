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

    /** Občutljivost drsnika za zoom, 0–100 (ključ ostane "wheelSens" zaradi združljivosti). */
    var wheelSensitivity: Int
        get() = p.getInt("wheelSens", 50)
        set(v) = p.edit().putInt("wheelSens", v).apply()

    /** Hitrost zooma na robu drsnika v podvojitvah/s (0,2 pri 0 do 2,0 pri 100). */
    val rockerMaxSpeed: Float get() = 0.2f + wheelSensitivity.coerceIn(0, 100) / 100f * 1.8f

    /** Točka gumba 5x na tem telefonu (0 = samodejno). */
    var teleTarget: Float
        get() = p.getFloat("teleTarget", 0f)
        set(v) = p.edit().putFloat("teleTarget", v).apply()

    /** Gumbi za zoom nad in pod drsnikom (od zgoraj navzdol), npr. "T 2 1,8"; T = točka telefota. */
    var zoomPresetsTop: String get() = str("presetsTop", "T 2 1,8"); set(v) = putStr("presetsTop", v.trim())
    var zoomPresetsBottom: String get() = str("presetsBottom", "1,3 1,2 1"); set(v) = putStr("presetsBottom", v.trim())

    /** Časovni žigi zvoka iz števila vzorcev (proti pokanju). */
    var audioBufferTs: Boolean
        get() = p.getBoolean("audioBufTs", true)
        set(v) = p.edit().putBoolean("audioBufTs", v).apply()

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

    /** Predloga za nove dogodke; oznake glej TitleBuilder. */
    var tplTitle: String get() = str("tplTitle", TitleBuilder.DEFAULT_TITLE); set(v) = putStr("tplTitle", v)
    var tplDescription: String
        get() = str("tplDesc", TitleBuilder.DEFAULT_DESCRIPTION)
        set(v) = putStr("tplDesc", v)

    /** Ime naše ekipe v naslovu. */
    var teamName: String get() = str("teamName", "Komen"); set(v) = putStr("teamName", v.trim())
    var lastHome: Boolean get() = p.getBoolean("lastHome", true); set(v) = p.edit().putBoolean("lastHome", v).apply()
    /** Zadnja uporabljena ura začetka (HH:mm). */
    var lastTime: String get() = str("lastTime", "15:00"); set(v) = putStr("lastTime", v)
    val hasLastCompetition: Boolean get() = p.contains("lastComp")
    var historySyncedAt: Long
        get() = p.getLong("histSync", 0L)
        set(v) = p.edit().putLong("histSync", v).apply()
    var lastCompetition: String
        get() = str("lastComp", "Primorska članska liga 2026/27")
        set(v) = putStr("lastComp", v.trim())

    /** Zgodovina (najnovejše prvo), shranjena kot vrstice. */
    private fun history(k: String, def: String = "") = str(k, def).split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    private fun remember(k: String, v: String, def: String = "") {
        val t = v.trim()
        if (t.isEmpty()) return
        putStr(k, (listOf(t) + history(k, def).filter { !it.equals(t, ignoreCase = true) }).take(40).joinToString("\n"))
    }
    private fun forget(k: String, v: String, def: String = "") =
        putStr(k, history(k, def).filter { it != v }.joinToString("\n"))

    private fun ck(comp: String) = comp.trim().lowercase()

    /** Vsi nasprotniki (za samodokončanje). */
    val opponents: List<String> get() = history("opponents")
    /** Nasprotniki v tem tekmovanju (hitri gumbi). */
    fun opponentsFor(comp: String): List<String> = history("opp_" + ck(comp))
    fun rememberOpponent(comp: String, v: String) { remember("opponents", v); remember("opp_" + ck(comp), v) }
    fun forgetOpponent(comp: String, v: String) = forget("opp_" + ck(comp), v)

    /** Zadnja ura in predvajalni seznam za tekmovanje (npr. U-13 ob 10:00 v svoj seznam). */
    fun compTime(comp: String): String? = p.getString("time_" + ck(comp), null)
    fun setCompTime(comp: String, v: String) = putStr("time_" + ck(comp), v)
    fun compPlaylist(comp: String): String? = p.getString("pl_" + ck(comp), null)
    fun setCompPlaylist(comp: String, v: String) = putStr("pl_" + ck(comp), v)

    private val defaultComps = "Primorska članska liga 2026/27"
    val competitions: List<String> get() = history("comps", defaultComps)
    fun rememberCompetition(v: String) = remember("comps", v, defaultComps)
    fun forgetCompetition(v: String) = forget("comps", v, defaultComps)

    /** Zadnji krog za tekmovanje (za samodejni naslednji krog). */
    fun lastRound(comp: String): Int = p.getInt("round_" + comp.trim().lowercase(), 0)
    fun setLastRound(comp: String, round: Int) = p.edit().putInt("round_" + comp.trim().lowercase(), round).apply()
    var tplPrivacy: String get() = str("tplPrivacy", "public"); set(v) = putStr("tplPrivacy", v)
    var tplCategory: String get() = str("tplCategory", "17"); set(v) = putStr("tplCategory", v)
    var tplLatency: String get() = str("tplLatency", "normal"); set(v) = putStr("tplLatency", v)
    var tplTags: String get() = str("tplTags", "NK Komen, nogomet, Komen"); set(v) = putStr("tplTags", v)
    var tplPlaylist: String get() = str("tplPlaylist", ""); set(v) = putStr("tplPlaylist", v)
    var tplDvr: Boolean get() = p.getBoolean("tplDvr", true); set(v) = p.edit().putBoolean("tplDvr", v).apply()
    var tplKids: Boolean get() = p.getBoolean("tplKids", false); set(v) = p.edit().putBoolean("tplKids", v).apply()

    // ---------------- Grafika na prenosu (faza 4) ----------------

    var overlayOn: Boolean get() = p.getBoolean("ovlOn", false); set(v) = p.edit().putBoolean("ovlOn", v).apply()
    /** Naslov spletnega overlaya ("" = rezultat vodi ta telefon). */
    var overlayUrl: String get() = str("ovlUrl", ""); set(v) = putStr("ovlUrl", v)
    var overlayLayers: List<Layer>
        get() = runCatching { Layer.fromJson(str("ovlLayers", "")) }.getOrDefault(Layer.DEFAULT)
        set(v) = putStr("ovlLayers", Layer.toJson(v))
    var matchJson: String get() = str("match", ""); set(v) = putStr("match", v)
    /** Dogodek, za katerega je tabla že pripravljena. */
    var overlayEventId: String get() = str("ovlEvent", ""); set(v) = putStr("ovlEvent", v)
    var teamColor: String get() = str("teamColor", "#3D9B3A"); set(v) = putStr("teamColor", v)
    /** Dolžina polčasa za tekmovanje (mlajše selekcije igrajo krajše). */
    fun compHalf(comp: String): Int = p.getInt("half_" + ck(comp), 45)
    fun setCompHalf(comp: String, v: Int) = p.edit().putInt("half_" + ck(comp), v).apply()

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
