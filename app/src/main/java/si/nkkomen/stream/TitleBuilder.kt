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
}
