package desk.stoney

import java.time.Instant
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class GlobeTest {
    @Test fun equinoxPointsNearEquatorAndNoonMeridian(){
        val sun=subsolarPoint(Instant.parse("2026-03-20T12:00:00Z"))
        assertTrue(abs(sun.lat)<.2)
        assertTrue(sun.lon in 1.3..2.4)
        assertTrue(lightAtGlobe(EarthView(0.0,0.0),sun).front>.99)
        assertTrue(lightAtGlobe(EarthView(0.0,180.0),sun).front<-.99)
    }
    @Test fun seasonalTiltAndNight(){
        val june=subsolarPoint(Instant.parse("2026-06-21T00:00:00Z"))
        val december=subsolarPoint(Instant.parse("2026-12-21T00:00:00Z"))
        assertEquals(23.44,june.lat,.07)
        assertEquals(-23.44,december.lat,.07)
        assertTrue(lightAtGlobe(EarthView(78.0,0.0),june).front>0)
        assertTrue(lightAtGlobe(EarthView(78.0,0.0),december).front<0)
    }
    @Test fun noMirroringOnOrthographicDisc(){
        val east=lightAtGlobe(EarthView(0.0,0.0),EarthView(0.0,90.0))
        assertEquals(1.0,east.east,.000001)
        assertEquals(0.0,east.front,.000001)
        val north=lightAtGlobe(EarthView(0.0,0.0),EarthView(90.0,0.0))
        assertEquals(1.0,north.north,.000001)
        val pole=EarthView(51.8,-18.3)
        assertEquals(1.0,lightAtGlobe(pole,pole).front,.000001)
        assertEquals(-2.0,longitudeArc(358.0),.000001)
        assertEquals(2.0,longitudeArc(-358.0),.000001)
    }
}
