package si.nkkomen.stream

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.math.abs

/**
 * Stanje tekme za grafiko: vodeno na tem telefonu (z razveljavitvijo, shranjeno po vsakem ukazu)
 * ali prebrano s spletnega overlaya, ki ga nekdo vodi v administraciji na drugem telefonu.
 */
class MatchSource(private val settings: Settings) {

    private class Undo(val label: String, val state: MatchState)

    private var local: MatchState
    private val history = ArrayList<Undo>()

    private var remote: MatchState? = null
    private var offset: Long? = null      // ura strežnika − ura telefona
    private var lastOk = 0L
    private var job: Job? = null

    val isRemote: Boolean get() = settings.overlayUrl.isNotBlank()

    val state: MatchState? get() = if (isRemote) remote else local
    fun now(): Long = System.currentTimeMillis() + if (isRemote) offset ?: 0 else 0

    /** Povezava s spletnim overlayem (zadnji odgovor v 5 s). */
    val online: Boolean get() = System.currentTimeMillis() - lastOk < 5000

    val undoLabel: String? get() = history.lastOrNull()?.label

    init {
        val saved = runCatching { JSONObject(settings.matchJson) }.getOrNull()
        local = runCatching { MatchState.fromJson(saved!!.getJSONObject("state")) }.getOrNull() ?: blank()
        runCatching {
            val a = saved!!.getJSONArray("history")
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                history += Undo(it.getString("label"), MatchState.fromJson(it.getJSONObject("state")))
            }
        }
    }

    // ---------- Vodenje na telefonu ----------

    private fun blank() = MatchState(newId(), Team("DOMAČI", settings.teamColor), Team("GOSTJE", OTHER_COLOR))

    fun newId(): String = UUID.randomUUID().toString()

    fun act(label: String, change: (MatchState, Long) -> MatchState) {
        val next = change(local, System.currentTimeMillis())
        if (next == local) return
        history += Undo(label, local)
        if (history.size > 30) history.removeAt(0)
        local = next
        save()
    }

    fun undo() {
        val u = history.removeLastOrNull0() ?: return
        local = u.state
        save()
    }

    // removeLastOrNull bi se na starejših Androidih lahko povezal z metodo iz API 35
    private fun ArrayList<Undo>.removeLastOrNull0(): Undo? = if (isEmpty()) null else removeAt(size - 1)

    private fun save() {
        settings.matchJson = JSONObject().put("state", local.toJson())
            .put("history", JSONArray().also { a ->
                for (u in history) a.put(JSONObject().put("label", u.label).put("state", u.state.toJson()))
            }).toString()
    }

    /** Nova tekma (0 : 0); ekipi in dolžina polčasa iz izbranega dogodka, če je v obliki predloge. */
    fun newMatch() = act("Nova tekma") { s, _ ->
        fromEvent() ?: s.copy(matchId = newId(), period = 0, status = "pre", running = false,
            baseMs = 0, since = 0, addedTime = 0, goals = emptyList())
    }

    private fun fromEvent(): MatchState? {
        val t = teamsFromTitle(settings.tplTitle, settings.teamName, settings.eventTitle) ?: return null
        val ours = settings.teamName.lowercase()
        fun team(name: String) = Team(name, if (name.lowercase() == ours) settings.teamColor else OTHER_COLOR)
        return MatchState(newId(), team(t.first), team(t.second), halfLength = settings.compHalf(t.third))
    }

    /**
     * Ob izbiri drugega dogodka pripravi tablo zanj. Vrne true, če se tekma na tabli še igra
     * in je zato ostala nespremenjena.
     */
    fun syncEvent(): Boolean {
        if (isRemote || settings.eventId.isBlank() || settings.eventId == settings.overlayEventId) return false
        settings.overlayEventId = settings.eventId
        if (fromEvent() == null) return false
        if (local.status == "play" || local.status == "break") return true
        newMatch()
        return false
    }

    // ---------- Spletni overlay ----------

    fun startPolling(scope: CoroutineScope) {
        stopPolling()
        if (!isRemote) return
        job = scope.launch {
            while (isActive) {
                val url = settings.overlayUrl
                val t0 = System.currentTimeMillis()
                runCatching { withContext(Dispatchers.IO) { fetch("$url/api/state") } }
                    .onSuccess { body ->
                        runCatching {
                            val next = MatchState.fromJson(body.getJSONObject("state"))
                            updateOffset(body.getLong("now"), t0, System.currentTimeMillis())
                            remote = next
                            lastOk = System.currentTimeMillis()
                        }
                    }   // brez povezave: zadnje stanje ostane, ura teče naprej
                delay(1000)
            }
        }
    }

    fun stopPolling() { job?.cancel(); job = null }

    fun setUrl(url: String) {
        if (url != settings.overlayUrl) { remote = null; offset = null; lastOk = 0 }
        settings.overlayUrl = url
    }

    /** Gladko, da sekunde ne poskakujejo (enako kot public/sync.js). */
    private fun updateOffset(serverNow: Long, t0: Long, t1: Long) {
        val sample = serverNow - (t0 + t1) / 2
        val o = offset
        offset = if (o == null || abs(sample - o) > 2000) sample else o + (sample - o) / 5
    }

    private fun fetch(url: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 5000
        c.useCaches = false
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val OTHER_COLOR = "#C8102E"

        /** "moj-overlay.onrender.com/admin" → "https://moj-overlay.onrender.com"; "" = brez; null = neveljavno. */
        fun cleanUrl(input: String): String? {
            val t = input.trim()
            if (t.isEmpty()) return ""
            if (t.startsWith("http://", true)) return null
            val u = "https://" + t.removePrefix("https://").removePrefix("HTTPS://").substringBefore('?').trimEnd('/')
                .removeSuffix("/overlay").removeSuffix("/admin").trimEnd('/')
            return if (Regex("""^https://[A-Za-z0-9.-]+\.[A-Za-z]{2,}(:\d+)?$""").matches(u)) u else null
        }
    }
}
