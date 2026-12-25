package si.nkkomen.stream

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedTestTest {
    private fun advice(mbps: Double) = SpeedTest.advise(mbps).let { Triple(QUALITIES[it.qualityIndex].label, it.fps, it.level) }

    @Test fun priporocila() {
        assertEquals(Triple("720p", 30, SpeedTest.Level.BAD), advice(2.0))
        assertEquals(Triple("720p", 30, SpeedTest.Level.WEAK), advice(4.0))
        assertEquals(Triple("720p", 30, SpeedTest.Level.OK), advice(7.0))
        assertEquals(Triple("720p", 60, SpeedTest.Level.OK), advice(10.0))
        assertEquals(Triple("1080p", 30, SpeedTest.Level.OK), advice(13.0))
        assertEquals(Triple("1080p", 60, SpeedTest.Level.OK), advice(19.0))
        assertEquals(Triple("1440p", 30, SpeedTest.Level.OK), advice(25.0))
        assertEquals(Triple("4K (2160p)", 30, SpeedTest.Level.OK), advice(49.0))
    }

    @Test fun stabilnaHitrostUpostevaPadce() {
        val r = SpeedTest.Result(listOf(20.0, 20.0, 5.0, 20.0, 6.0, 20.0, 8.0, 20.0, 20.0), 30, 20)
        assertEquals(7.0, r.stable, 0.001)
    }
}
