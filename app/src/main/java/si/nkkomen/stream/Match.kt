package si.nkkomen.stream

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Logika tekme za grafiko: ura, deli tekme, goli, strelci. Pravila in oblika JSON so enaki kot v
 * repozitoriju Overlay (public/match.js), zato isti izris prikaže tekmo, vodeno na telefonu,
 * ali tekmo s spletnega overlaya (GET /api/state).
 */
const val HOME = "home"
const val AWAY = "away"
private const val MINUTE_MS = 60_000L

data class Team(val name: String, val color: String)

data class Goal(
    val id: String,
    val team: String,
    val player: String = "",
    val minute: String = "",
    val ownGoal: Boolean = false,
    val penalty: Boolean = false,
) {
    /** "13'", "67' (11 m)", "45+1' (ag)" */
    val text: String
        get() = ((if (minute.isNotEmpty()) "$minute'" else "") +
            (if (penalty) " (11 m)" else "") + (if (ownGoal) " (ag)" else "")).trim()
}

data class ClockView(val text: String, val overtime: String, val label: String)

/** Strelec z vsemi svojimi goli: "Novak" → "13', 67' (11 m)". */
data class Scorer(val player: String, val goals: String)

data class MatchState(
    val matchId: String,
    val home: Team,
    val away: Team,
    val halfLength: Int = 45,
    val extraLength: Int = 15,
    /** Spletni overlay lahko tablo skrije (na telefonu se skrije v urejevalniku). */
    val showOverlay: Boolean = true,
    val showScorers: Boolean = true,
    /** 0 = pred tekmo, 1–2 = polčasa, 3–4 = podaljška */
    val period: Int = 0,
    /** pre | play | break | end */
    val status: String = "pre",
    val running: Boolean = false,
    /** Igralni čas = baseMs + (zdaj − since), če ura teče; sicer baseMs. */
    val baseMs: Long = 0,
    val since: Long = 0,
    val addedTime: Int = 0,
    val goals: List<Goal> = emptyList(),
) {
    // ---------- Ura ----------

    private fun periodStartMs(p: Int): Long {
        val half = halfLength * MINUTE_MS
        return when (p) { 2 -> half; 3 -> 2 * half; 4 -> 2 * half + extraLength * MINUTE_MS; else -> 0 }
    }

    private fun periodEndMs(p: Int): Long {
        val half = halfLength * MINUTE_MS
        val extra = extraLength * MINUTE_MS
        return when (p) { 1 -> half; 2 -> 2 * half; 3 -> 2 * half + extra; 4 -> 2 * half + 2 * extra; else -> 0 }
    }

    fun clockMs(now: Long): Long = if (running) baseMs + (now - since).coerceAtLeast(0) else baseMs

    fun clockView(now: Long): ClockView = when (status) {
        "pre" -> ClockView("00:00", "", "PRED TEKMO")
        "break" -> ClockView(if (period == 1) "POLČAS" else "ODMOR", "", "")
        "end" -> ClockView("KONEC", "", "")
        else -> {
            val ms = clockMs(now)
            val end = periodEndMs(period)
            ClockView(
                formatClock(minOf(ms, end)),
                if (ms > end) formatOvertime(ms - end) else "",
                PERIOD_LABEL.getOrElse(period) { "" },
            )
        }
    }

    /** Minuta po nogometnem pravilu: 12:34 → "13", 45:30 v 1. polčasu → "45+1". */
    fun minuteAt(now: Long): String {
        if (period == 0) return ""
        val ms = clockMs(now)
        val end = periodEndMs(period)
        return if (ms >= end) "${end / MINUTE_MS}+${(ms - end) / MINUTE_MS + 1}" else "${ms / MINUTE_MS + 1}"
    }

    // ---------- Rezultat in strelci ----------

    fun score(team: String): Int = goals.count { it.team == team }

    val sortedGoals: List<Goal> get() = goals.sortedBy { minuteValue(it.minute) }   // stabilno

    fun scorers(team: String): List<Scorer> = sortedGoals.filter { it.team == team }
        .groupBy { it.player.trim().lowercase() }.values
        .map { g -> Scorer(g[0].player.trim(), g.map { it.text }.filter { it.isNotEmpty() }.joinToString(", ")) }

    fun team(id: String): Team = if (id == HOME) home else away

    // ---------- Ukazi (vrnejo novo stanje; če se nič ne spremeni, isti objekt) ----------

    /** Čas ukaza ne sme biti pred zadnjim dogodkom ure. */
    private fun at(now: Long) = maxOf(now, since)

    private fun stopped(t: Long) = if (!running) this
        else copy(running = false, baseMs = baseMs + (t - since).coerceAtLeast(0), since = t)

    fun startPeriod(p: Int, now: Long): MatchState = if (p !in 1..4 || p <= period) this
        else copy(period = p, status = "play", addedTime = 0, running = true, baseMs = periodStartMs(p), since = at(now))

    fun endPeriod(now: Long): MatchState = if (status != "play") this else stopped(at(now)).copy(status = "break")

    fun endMatch(now: Long): MatchState =
        if (status == "end" || status == "pre") this else stopped(at(now)).copy(status = "end")

    fun toggleClock(now: Long): MatchState = when {
        status != "play" -> this
        running -> stopped(at(now))
        else -> copy(running = true, since = at(now))
    }

    fun adjustClock(deltaMs: Long, now: Long): MatchState {
        if (status != "play") return this
        val current = clockMs(at(now))
        val target = maxOf(periodStartMs(period), current + deltaMs)
        return if (target == current) this else copy(baseMs = baseMs + (target - current))
    }

    fun withLengths(half: Int, extra: Int): MatchState {
        if (half == halfLength && extra == extraLength) return this
        val next = copy(halfLength = half, extraLength = extra)
        // Ura obdrži odmik od začetka trenutnega dela tekme
        val shift = next.periodStartMs(period) - periodStartMs(period)
        return if (status == "pre") next else next.copy(baseMs = baseMs + shift)
    }

    fun addGoal(team: String, id: String, now: Long): MatchState =
        copy(goals = goals + Goal(id, team, minute = minuteAt(now)))

    fun updateGoal(goal: Goal): MatchState = copy(goals = goals.map { if (it.id == goal.id) goal else it })
    fun removeGoal(id: String): MatchState = copy(goals = goals.filter { it.id != id })

    /** Naslednji koraki tekme za gumbe (prvi je najverjetnejši). */
    fun nextSteps(): List<Step> {
        val endMatch = Step("Konec tekme") { s, now -> s.endMatch(now) }
        fun start(p: Int) = Step("Začni ${PERIOD_ACC[p]}") { s, now -> s.startPeriod(p, now) }
        return when (status) {
            "pre" -> listOf(start(1))
            "end" -> emptyList()
            "play" -> when (period) {
                2 -> listOf(endMatch, Step("Konec 2. polčasa (podaljšek)") { s, now -> s.endPeriod(now) })
                4 -> listOf(endMatch)
                else -> listOf(Step("Konec ${PERIOD_GEN[period]}") { s, now -> s.endPeriod(now) })
            }
            else -> if (period == 2) listOf(start(3), endMatch) else if (period < 4) listOf(start(period + 1)) else listOf(endMatch)
        }
    }

    class Step(val label: String, val run: (MatchState, Long) -> MatchState)

    fun toJson(): JSONObject = JSONObject()
        .put("matchId", matchId)
        .put("home", JSONObject().put("name", home.name).put("color", home.color))
        .put("away", JSONObject().put("name", away.name).put("color", away.color))
        .put("halfLength", halfLength).put("extraLength", extraLength)
        .put("display", JSONObject().put("overlay", showOverlay).put("scorers", showScorers))
        .put("period", period).put("status", status)
        .put("clock", JSONObject().put("running", running).put("baseMs", baseMs).put("since", since))
        .put("addedTime", addedTime)
        .put("goals", JSONArray().also { arr ->
            for (g in goals) arr.put(JSONObject().put("id", g.id).put("team", g.team).put("player", g.player)
                .put("minute", g.minute).put("ownGoal", g.ownGoal).put("penalty", g.penalty))
        })

    companion object {
        private val PERIOD_LABEL = listOf("", "1. POLČAS", "2. POLČAS", "1. PODALJŠEK", "2. PODALJŠEK")
        private val PERIOD_GEN = listOf("", "1. polčasa", "2. polčasa", "1. podaljška", "2. podaljška")
        private val PERIOD_ACC = listOf("", "1. polčas", "2. polčas", "1. podaljšek", "2. podaljšek")
        private val MINUTE_RE = Regex("""^(\d{1,3})(?:\+(\d{1,2}))?$""")

        fun formatClock(ms: Long): String {
            val s = ms.coerceAtLeast(0) / 1000
            return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
        }

        fun formatOvertime(ms: Long): String {
            val s = ms.coerceAtLeast(0) / 1000
            return String.format(Locale.US, "+%d:%02d", s / 60, s % 60)
        }

        private fun minuteValue(minute: String): Int {
            val m = MINUTE_RE.find(minute) ?: return Int.MAX_VALUE
            return m.groupValues[1].toInt() * 100 + (m.groupValues[2].toIntOrNull() ?: 0)
        }

        /** "23'" → "23", "45 + 2" → "45+2"; prazno je dovoljeno, neveljavno vrne null. */
        fun cleanMinute(input: String): String? {
            val m = input.replace(Regex("\\s+"), "").removeSuffix("'")
            return if (m.isEmpty() || MINUTE_RE.matches(m)) m else null
        }

        fun fromJson(o: JSONObject): MatchState {
            fun team(k: String, def: Team): Team {
                val t = o.optJSONObject(k) ?: return def
                return Team(t.optString("name", def.name), t.optString("color", def.color))
            }
            val display = o.optJSONObject("display")
            val clock = o.optJSONObject("clock")
            val arr = o.optJSONArray("goals")
            return MatchState(
                matchId = o.getString("matchId"),
                home = team("home", Team("DOMAČI", "#3D9B3A")),
                away = team("away", Team("GOSTJE", "#C8102E")),
                halfLength = o.optInt("halfLength", 45),
                extraLength = o.optInt("extraLength", 15),
                showOverlay = display?.optBoolean("overlay", true) ?: true,
                showScorers = display?.optBoolean("scorers", true) ?: true,
                period = o.optInt("period", 0),
                status = o.optString("status", "pre"),
                running = clock?.optBoolean("running", false) ?: false,
                baseMs = clock?.optLong("baseMs", 0) ?: 0,
                since = clock?.optLong("since", 0) ?: 0,
                addedTime = o.optInt("addedTime", 0),
                goals = (0 until (arr?.length() ?: 0)).map { i ->
                    val g = arr!!.getJSONObject(i)
                    Goal(g.optString("id"), g.optString("team"), g.optString("player"), g.optString("minute"),
                        g.optBoolean("ownGoal"), g.optBoolean("penalty"))
                },
            )
        }
    }
}

/** Domači in gostje iz naslova dogodka: po predlogi, sicer "A : B | ...". */
fun teamsFromTitle(template: String, team: String, title: String): Triple<String, String, String>? {
    TitleBuilder.parse(template, team, title)?.let { p ->
        return if (p.home) Triple(team, p.opponent, p.competition) else Triple(p.opponent, team, p.competition)
    }
    val parts = title.substringBefore("|").split(Regex("\\s+:\\s+"))
    if (parts.size != 2 || parts.any { it.isBlank() }) return null
    return Triple(parts[0].trim(), parts[1].trim(), "")
}
