package si.nkkomen.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/** Napovedan / aktiven YouTube dogodek (liveBroadcast). */
data class Broadcast(
    val id: String,
    val title: String,
    val scheduledStart: Instant?,
    val lifeCycle: String,      // created, ready, testing, live, complete ...
    val privacy: String,
    val boundStreamId: String?,
)

/** Pretok (ključ) za oddajanje. */
data class StreamInfo(val id: String, val key: String, val rtmp: String, val rtmps: String)

/** Vse, kar uporabnik nastavi pri novem dogodku. */
data class EventDraft(
    val title: String,
    val description: String,
    val start: Instant,
    val privacy: String,          // public / unlisted / private
    val categoryId: String,       // 17 = Šport
    val latency: String,          // normal / low / ultraLow
    val dvr: Boolean,
    val madeForKids: Boolean,
    val tags: List<String>,
    val playlistId: String?,
    val thumbnailJpeg: ByteArray?,
)

/**
 * Minimalen odjemalec za YouTube Data API v3 (HttpURLConnection + org.json).
 * Vsi klici tečejo na Dispatchers.IO.
 */
class YouTubeApi(private val token: String) {

    // ---------------- Dogodki ----------------

    suspend fun listUpcomingAndActive(): List<Broadcast> = withContext(Dispatchers.IO) {
        val out = ArrayList<Broadcast>()
        for (status in listOf("active", "upcoming")) {
            val j = get("liveBroadcasts", "part" to "id,snippet,status,contentDetails",
                "broadcastStatus" to status, "broadcastType" to "all", "maxResults" to "50")
            val items = j.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) out += parseBroadcast(items.getJSONObject(i))
        }
        out.sortedBy { it.scheduledStart ?: Instant.MAX }
    }

    /** Vsi prenosi kanala (pretekli, aktivni, napovedani), največ [maxPages]×50. */
    suspend fun listAllBroadcasts(maxPages: Int = 6): List<Broadcast> = withContext(Dispatchers.IO) {
        val out = ArrayList<Broadcast>()
        var token: String? = null
        var page = 0
        do {
            val params = mutableListOf("part" to "id,snippet,status,contentDetails",
                "broadcastStatus" to "all", "broadcastType" to "all", "maxResults" to "50")
            token?.let { params += "pageToken" to it }
            val j = request("GET", "liveBroadcasts", null, params)
            val items = j.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) out += parseBroadcast(items.getJSONObject(i))
            token = j.optString("nextPageToken").takeIf { it.isNotBlank() }
            page++
        } while (token != null && page < maxPages)
        out
    }

    /** ID-ji videov v predvajalnem seznamu (največ [maxPages]×50). */
    suspend fun playlistVideoIds(playlistId: String, maxPages: Int = 4): Set<String> = withContext(Dispatchers.IO) {
        val out = HashSet<String>()
        var token: String? = null
        var page = 0
        do {
            val params = mutableListOf("part" to "contentDetails", "playlistId" to playlistId, "maxResults" to "50")
            token?.let { params += "pageToken" to it }
            val j = request("GET", "playlistItems", null, params)
            val items = j.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                items.getJSONObject(i).optJSONObject("contentDetails")?.optString("videoId")
                    ?.takeIf { it.isNotBlank() }?.let { out += it }
            }
            token = j.optString("nextPageToken").takeIf { it.isNotBlank() }
            page++
        } while (token != null && page < maxPages)
        out
    }

    suspend fun getBroadcast(id: String): Broadcast? = withContext(Dispatchers.IO) {
        val j = get("liveBroadcasts", "part" to "id,snippet,status,contentDetails", "id" to id)
        j.optJSONArray("items")?.optJSONObject(0)?.let { parseBroadcast(it) }
    }

    private fun parseBroadcast(o: JSONObject): Broadcast {
        val sn = o.optJSONObject("snippet") ?: JSONObject()
        val st = o.optJSONObject("status") ?: JSONObject()
        val cd = o.optJSONObject("contentDetails") ?: JSONObject()
        return Broadcast(
            id = o.getString("id"),
            title = sn.optString("title"),
            scheduledStart = sn.optString("scheduledStartTime").takeIf { it.isNotBlank() }
                ?.let { runCatching { Instant.parse(it) }.getOrNull() },
            lifeCycle = st.optString("lifeCycleStatus"),
            privacy = st.optString("privacyStatus"),
            boundStreamId = cd.optString("boundStreamId").takeIf { it.isNotBlank() },
        )
    }

    /**
     * Ustvari dogodek z vsemi nastavitvami. Vrne ID (je hkrati ID videa).
     * Koraki: liveBroadcasts.insert → videos.update (kategorija, oznake, jezik)
     * → thumbnails.set → playlistItems.insert. Napake po prvem koraku se zberejo v [warnings].
     */
    suspend fun createEvent(d: EventDraft, warnings: MutableList<String>): String = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("snippet", JSONObject()
                .put("title", d.title)
                .put("description", d.description)
                .put("scheduledStartTime", d.start.toString()))
            .put("status", JSONObject()
                .put("privacyStatus", d.privacy)
                .put("selfDeclaredMadeForKids", d.madeForKids))
            .put("contentDetails", JSONObject()
                .put("enableAutoStart", true)    // gre v živo, ko aplikacija začne pošiljati
                .put("enableAutoStop", false)    // izpad povezave ne konča dogodka
                .put("enableDvr", d.dvr)
                .put("recordFromStart", true)
                .put("latencyPreference", d.latency)
                .put("monitorStream", JSONObject().put("enableMonitorStream", false)))
        val created = send("POST", "liveBroadcasts", body, "part" to "snippet,status,contentDetails")
        val id = created.getString("id")

        runCatching {
            val snippet = JSONObject()
                .put("title", d.title)
                .put("description", d.description)
                .put("categoryId", d.categoryId)
                .put("defaultLanguage", "sl")
                .put("defaultAudioLanguage", "sl")
            if (d.tags.isNotEmpty()) snippet.put("tags", JSONArray(d.tags))
            send("PUT", "videos", JSONObject().put("id", id).put("snippet", snippet), "part" to "snippet")
        }.onFailure { warnings += "Kategorija/oznake: ${it.message}" }

        d.thumbnailJpeg?.let { jpeg ->
            runCatching { uploadThumbnail(id, jpeg) }
                .onFailure { warnings += "Thumbnail: ${it.message}" }
        }

        d.playlistId?.let { pl ->
            runCatching {
                send("POST", "playlistItems", JSONObject().put("snippet", JSONObject()
                    .put("playlistId", pl)
                    .put("resourceId", JSONObject().put("kind", "youtube#video").put("videoId", id))),
                    "part" to "snippet")
            }.onFailure { warnings += "Predvajalni seznam: ${it.message}" }
        }
        id
    }

    suspend fun deleteBroadcast(id: String) = withContext(Dispatchers.IO) {
        request("DELETE", "liveBroadcasts", null, listOf("id" to id))
        Unit
    }

    /** Zaključi dogodek na YouTubu (ker je samodejna ustavitev izklopljena). */
    suspend fun completeBroadcast(id: String) = withContext(Dispatchers.IO) {
        call("liveBroadcasts/transition", method = "POST",
            params = arrayOf("broadcastStatus" to "complete", "id" to id, "part" to "status"))
        Unit
    }

    suspend fun bind(broadcastId: String, streamId: String) = withContext(Dispatchers.IO) {
        call("liveBroadcasts/bind", method = "POST",
            params = arrayOf("id" to broadcastId, "streamId" to streamId, "part" to "id,contentDetails"))
        Unit
    }

    // ---------------- Pretok (ključ) ----------------

    /**
     * Poišče pretok aplikacije (po imenu) ali ga ustvari: spremenljiva ločljivost in fps,
     * da YouTube sprejme vse od 720p do 4K. Pretok je ponovno uporaben za vse dogodke.
     */
    suspend fun ensureStream(knownId: String?): StreamInfo = withContext(Dispatchers.IO) {
        val list = get("liveStreams", "part" to "id,snippet,cdn", "mine" to "true", "maxResults" to "50")
        val items = list.optJSONArray("items") ?: JSONArray()
        var found: JSONObject? = null
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            if (o.getString("id") == knownId ||
                (found == null && o.optJSONObject("snippet")?.optString("title") == STREAM_TITLE)) found = o
        }
        val o = found ?: send("POST", "liveStreams", JSONObject()
            .put("snippet", JSONObject().put("title", STREAM_TITLE)
                .put("description", "Ustvarila aplikacija NK Komen Stream"))
            .put("cdn", JSONObject()
                .put("ingestionType", "rtmp")
                .put("resolution", "variable")
                .put("frameRate", "variable"))
            .put("contentDetails", JSONObject().put("isReusable", true)),
            "part" to "snippet,cdn,contentDetails")
        val ing = o.getJSONObject("cdn").getJSONObject("ingestionInfo")
        StreamInfo(
            id = o.getString("id"),
            key = ing.getString("streamName"),
            rtmp = ing.optString("ingestionAddress", YOUTUBE_RTMP),
            rtmps = ing.optString("rtmpsIngestionAddress", YOUTUBE_RTMPS),
        )
    }

    // ---------------- Predvajalni seznami ----------------

    suspend fun listPlaylists(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val j = get("playlists", "part" to "id,snippet", "mine" to "true", "maxResults" to "50")
        val items = j.optJSONArray("items") ?: JSONArray()
        (0 until items.length()).map {
            val o = items.getJSONObject(it)
            o.getString("id") to (o.optJSONObject("snippet")?.optString("title") ?: o.getString("id"))
        }
    }

    // ---------------- HTTP ----------------

    private fun uploadThumbnail(videoId: String, jpeg: ByteArray) {
        val url = URL("https://www.googleapis.com/upload/youtube/v3/thumbnails/set?videoId=" + enc(videoId))
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Content-Type", "image/jpeg")
        c.setFixedLengthStreamingMode(jpeg.size)
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.outputStream.use { it.write(jpeg) }
        readResponse(c)
    }

    private fun get(path: String, vararg params: Pair<String, String>) = request("GET", path, null, params.toList())

    private fun call(path: String, method: String, params: Array<Pair<String, String>>) =
        request(method, path, null, params.toList())

    private fun send(method: String, path: String, body: JSONObject, vararg params: Pair<String, String>) =
        request(method, path, body, params.toList())

    private fun request(method: String, path: String, body: JSONObject?, params: List<Pair<String, String>>): JSONObject {
        val q = params.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }
        val c = URL("$BASE/$path" + if (q.isNotEmpty()) "?$q" else "").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/json")
        c.connectTimeout = 15000
        c.readTimeout = 30000
        if (body != null) {
            val bytes = body.toString().toByteArray()
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
        } else if (method == "POST") {
            c.doOutput = true
            c.setFixedLengthStreamingMode(0)
            c.outputStream.close()
        }
        return readResponse(c)
    }

    private fun readResponse(c: HttpURLConnection): JSONObject {
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        if (code !in 200..299) {
            val msg = runCatching {
                val e = JSONObject(text).getJSONObject("error")
                val reason = e.optJSONArray("errors")?.optJSONObject(0)?.optString("reason")
                e.optString("message") + if (!reason.isNullOrBlank()) " ($reason)" else ""
            }.getOrDefault(text.take(300))
            throw YouTubeException("YouTube napaka $code: $msg")
        }
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        private const val BASE = "https://www.googleapis.com/youtube/v3"
        const val STREAM_TITLE = "NK Komen Stream (aplikacija)"

        val CATEGORIES = listOf(
            "17" to "Šport", "22" to "Ljudje in blogi", "24" to "Zabava",
            "25" to "Novice in politika", "29" to "Neprofitne organizacije",
        )
        val PRIVACY = listOf("public" to "Javno", "unlisted" to "Nenavedeno (samo s povezavo)", "private" to "Zasebno")
        val LATENCY = listOf(
            "normal" to "Normalen (najboljša kakovost, tudi 4K)",
            "low" to "Nizek",
            "ultraLow" to "Zelo nizek (brez 1440p/4K)",
        )
    }
}
