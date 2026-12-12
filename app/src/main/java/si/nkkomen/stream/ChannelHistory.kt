package si.nkkomen.stream

import android.util.Log
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Zgodovina tekem iz YouTube kanala: iz naslovov vseh prenosov prebere tekmovanja,
 * nasprotnike, zadnji krog, običajno uro in predvajalni seznam za vsako tekmovanje
 * ter jih zapiše v nastavitve. Kanal je skupni vir za vse telefone in uporabnike.
 */
object ChannelHistory {

    data class Summary(val matches: Int, val competitions: Int, val skipped: Int)

    private data class Item(val b: Broadcast, val p: TitleBuilder.Parsed, val time: Instant)

    suspend fun sync(api: YouTubeApi, settings: Settings): Summary {
        val all = api.listAllBroadcasts()
        val items = all.mapNotNull { b ->
            val p = TitleBuilder.parse(settings.tplTitle, settings.teamName, b.title) ?: return@mapNotNull null
            Item(b, p, b.scheduledStart ?: Instant.EPOCH)
        }.sortedByDescending { it.time }   // najnovejše prvo

        // Predvajalni seznam za tekmovanje: tisti, ki vsebuje njegov zadnji prenos
        val newestPerComp = items.groupBy { it.p.competition.lowercase() }.mapValues { it.value.first() }
        val playlistOf = HashMap<String, String>()   // videoId → playlistId
        runCatching {
            for ((plId, _) in api.listPlaylists()) {
                val ids = api.playlistVideoIds(plId)
                for (it in newestPerComp.values) if (it.b.id in ids && it.b.id !in playlistOf) playlistOf[it.b.id] = plId
            }
        }.onFailure { Log.w(TAG, "Predvajalni seznami: ${it.message}") }

        val zone = ZoneId.systemDefault()
        val hhmm = DateTimeFormatter.ofPattern("HH:mm")

        // Zapiši od najstarejšega proti najnovejšemu, da so v "zgodovini" najnovejši prvi
        for (it in items.asReversed()) {
            settings.rememberCompetition(it.p.competition)
            settings.rememberOpponent(it.p.competition, it.p.opponent)
        }
        for ((_, list) in items.groupBy { it.p.competition.lowercase() }) {
            val newest = list.first()
            val comp = newest.p.competition
            list.mapNotNull { it.p.round.toIntOrNull() }.maxOrNull()?.let { settings.setLastRound(comp, it) }
            if (newest.time != Instant.EPOCH) settings.setCompTime(comp, newest.time.atZone(zone).format(hhmm))
            playlistOf[newest.b.id]?.let { settings.setCompPlaylist(comp, it) }
        }
        // Nov telefon: privzeto tekmovanje = zadnje uporabljeno na kanalu
        if (!settings.hasLastCompetition) items.firstOrNull()?.let { settings.lastCompetition = it.p.competition }
        settings.historySyncedAt = System.currentTimeMillis()

        val s = Summary(items.size, newestPerComp.size, all.size - items.size)
        Log.i(TAG, "Zgodovina s kanala: $s")
        return s
    }

    private const val TAG = "NKZgodovina"
}
