package si.nkkomen.stream

/**
 * Sestavi naslov/opis dogodka iz predloge, npr.
 * "{doma} : {gostje} | {krog}, {tekmovanje} | {datum}"
 *   → "Komen : Košana | 13. krog, Primorska članska liga 2026/27 | 29.11.2026"
 * Prazna polja se izpustijo skupaj z ločili okoli njih.
 */
object TitleBuilder {
    const val DEFAULT_TITLE = "{doma} : {gostje} | {krog}, {tekmovanje} | {datum}"
    const val DEFAULT_DESCRIPTION = "{doma} : {gostje} v živo – {krog}, {tekmovanje}, {datum} ob {ura}."

    const val LEGEND = "{doma} {gostje} {ekipa} {nasprotnik} {krog} {tekmovanje} {datum} {ura}"

    data class Match(
        val team: String,
        val opponent: String,
        val home: Boolean,
        val round: String,        // "13" → "13. krog", drugače dobesedno (npr. "Polfinale")
        val competition: String,
        val date: String,         // "29.11.2026"
        val time: String,         // "15:00"
    )

    fun roundText(round: String): String {
        val r = round.trim()
        return if (r.toIntOrNull() != null) "$r. krog" else r
    }

    fun build(template: String, m: Match): String {
        val opp = m.opponent.trim().ifEmpty { "…" }
        val values = mapOf(
            "doma" to if (m.home) m.team else opp,
            "gostje" to if (m.home) opp else m.team,
            "ekipa" to m.team,
            "nasprotnik" to opp,
            "krog" to roundText(m.round),
            "tekmovanje" to m.competition.trim(),
            "datum" to m.date,
            "ura" to m.time,
        )
        var t = template
        // Prazna polja: odstrani skupaj z ločilom
        for ((k, v) in values) if (v.isBlank()) {
            for (sep in listOf(", ", " | ", " – ", " - ", " ")) {
                t = t.replace("{$k}$sep", "").replace("$sep{$k}", "")
            }
            t = t.replace("{$k}", "")
        }
        for ((k, v) in values) t = t.replace("{$k}", v)
        return t.trim().trim('|', ',', '–', '-').trim()
    }

    data class Parsed(val opponent: String, val home: Boolean, val round: String, val competition: String)

    /**
     * Prebere naslov, sestavljen po [template] (tudi različico brez kroga).
     * Vrne null, če naslov ni v tej obliki ali v njem ni naše ekipe [team].
     */
    fun parse(template: String, team: String, title: String): Parsed? {
        val variants = listOf(
            template,
            template.replace("{krog}, ", "").replace(", {krog}", "").replace("{krog}", ""),
        ).distinct()
        for (tpl in variants) {
            val g = matchTemplate(tpl, title) ?: continue
            val home: Boolean
            val opponent: String
            val d = g["doma"]; val a = g["gostje"]
            when {
                d != null && a != null && sameTeam(d, team) -> { home = true; opponent = a }
                d != null && a != null && sameTeam(a, team) -> { home = false; opponent = d }
                g["nasprotnik"] != null -> { home = true; opponent = g["nasprotnik"]!! }
                else -> continue
            }
            val comp = g["tekmovanje"]?.trim().orEmpty()
            if (comp.isEmpty() || opponent.isBlank()) continue
            val round = g["krog"]?.trim().orEmpty().let { r ->
                Regex("""^(\d+)\.\s*krog$""", RegexOption.IGNORE_CASE).find(r)?.groupValues?.get(1) ?: r
            }
            return Parsed(opponent.trim(), home, round, comp)
        }
        return null
    }

    private fun sameTeam(a: String, team: String) =
        a.trim().equals(team.trim(), ignoreCase = true) ||
            a.trim().lowercase().removePrefix("nk ").trim() == team.trim().lowercase().removePrefix("nk ").trim()

    /** Predlogo pretvori v regularni izraz: oznake → skupine, ostalo dobesedno (presledki prožni). */
    private fun matchTemplate(tpl: String, title: String): Map<String, String>? {
        val names = ArrayList<String>()
        val sb = StringBuilder("^\\s*")
        var i = 0
        val tag = Regex("""\{(\w+)\}""")
        for (m in tag.findAll(tpl)) {
            sb.append(literal(tpl.substring(i, m.range.first)))
            sb.append("(.+?)")
            names += m.groupValues[1]
            i = m.range.last + 1
        }
        sb.append(literal(tpl.substring(i))).append("\\s*$")
        val res = Regex(sb.toString()).find(title.trim()) ?: return null
        return names.mapIndexed { idx, n -> n to res.groupValues[idx + 1] }.toMap()
    }

    private fun literal(s: String): String =
        s.split(Regex("""\s+""")).joinToString("\\s*") { if (it.isEmpty()) "" else Regex.escape(it) }
}
