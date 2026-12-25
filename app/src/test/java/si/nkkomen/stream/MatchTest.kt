package si.nkkomen.stream

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Pravila so enaka kot v repozitoriju Overlay (test/clock.test.js, test/score.test.js). */
class MatchTest {
    private val min = 60_000L
    private val pre = MatchState("tekma-1", Team("Komen", "#3D9B3A"), Team("Košana", "#C8102E"))

    @Test fun uraInDodatek() {
        val s = pre.startPeriod(1, 1000)
        assertEquals("12:34", s.clockView(1000 + 12 * min + 34_000).text)
        assertEquals("13", s.minuteAt(1000 + 12 * min + 34_000))
        val v = s.clockView(1000 + 46 * min + 23_000)
        assertEquals(ClockView("45:00", "+1:23", "1. POLČAS"), v)
        assertEquals("45+2", s.minuteAt(1000 + 46 * min + 23_000))
    }

    @Test fun drugiPolcasSeZacnePriDolziniPolcasa() {
        val s = pre.withLengths(30, 10).startPeriod(1, 0).endPeriod(31 * min).startPeriod(2, 45 * min)
        assertEquals("30:00", s.clockView(45 * min).text)
        assertSame(s, s.startPeriod(1, 46 * min))
    }

    @Test fun ustavitevInPopravekUre() {
        val s = pre.startPeriod(1, 0).toggleClock(5 * min)
        assertEquals("05:00", s.clockView(9 * min).text)
        val t = s.toggleClock(10 * min).adjustClock(-min, 10 * min)
        assertEquals("05:00", t.clockView(11 * min).text)
        assertEquals("00:00", t.adjustClock(-60 * min, 10 * min).clockView(10 * min).text)
    }

    @Test fun goliInStrelci() {
        var s = pre.startPeriod(1, 0).addGoal(HOME, "a", 20 * min).addGoal(HOME, "b", 5 * min).addGoal(AWAY, "c", 6 * min)
        s = s.updateGoal(s.goals[0].copy(player = "Novak", penalty = true)).updateGoal(s.goals[1].copy(player = "novak"))
        assertEquals(2, s.score(HOME))
        assertEquals(listOf(Scorer("novak", "6', 21' (11 m)")), s.scorers(HOME))
        assertEquals(1, s.removeGoal("a").score(HOME))
        assertEquals(s, MatchState.fromJson(JSONObject(s.toJson().toString())))
    }

    @Test fun ekipeIzNaslova() {
        val title = "JADRAN Hrpelje-Kozina : Komen | 10. krog, Liga MNZ Koper U-13 B 2026/27 | 29.11.2026"
        assertEquals(Triple("JADRAN Hrpelje-Kozina", "Komen", "Liga MNZ Koper U-13 B 2026/27"),
            teamsFromTitle(TitleBuilder.DEFAULT_TITLE, "Komen", title))
        assertNull(teamsFromTitle(TitleBuilder.DEFAULT_TITLE, "Komen", "Trening v živo"))
    }

    @Test fun vnosi() {
        assertEquals("45+2", MatchState.cleanMinute("45 + 2'"))
        assertNull(MatchState.cleanMinute("abc"))
        assertEquals("https://x.onrender.com", MatchSource.cleanUrl("x.onrender.com/admin"))
        assertNull(MatchSource.cleanUrl("http://x.onrender.com"))
    }
}
