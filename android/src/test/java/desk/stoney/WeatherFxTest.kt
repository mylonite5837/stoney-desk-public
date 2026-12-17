package desk.stoney

import org.junit.Assert.*
import org.junit.Test

class WeatherFxTest {
    @Test fun adaptOnlyAfterSustainedFramePressure(){
        assertFalse(needsLightWeather(0,0))
        assertFalse(needsLightWeather(5,500_000_000L))
        assertFalse(needsLightWeather(10,34_000_000L*9+100_000_000L))
        assertTrue(needsLightWeather(10,10*63_000_000L))
    }
    @Test fun snowRecoversGraduallyAndIsCapped(){
        assertEquals(0f,capGrowth(-1f),0f)
        assertEquals(0f,capGrowth(0f),0f)
        assertEquals(0f,capGrowth(1f),0f)
        assertTrue(capGrowth(3f) in .01f.. .05f)
        assertTrue(capGrowth(10f) in .12f.. .19f)
        assertTrue(capGrowth(30f) in .45f.. .65f)
        assertTrue(capGrowth(60f) in .88f.. .99f)
        assertEquals(1f,capGrowth(73f),.0001f)
        assertEquals(1f,capGrowth(100000f),.0001f)
        var prior=0f
        for(i in 0..900){
            val depth=capGrowth(i/10f)
            assertTrue(depth in 0f..1f)
            assertTrue(depth>=prior)
            prior=depth
        }
    }
    @Test fun newlyWipedSurfaceRestartsFromZero(){
        val wipe=90f
        assertEquals(0f,capGrowth(90f-wipe),0f)
        assertTrue(capGrowth(100f-wipe)<capGrowth(100f)*.2f)
        assertEquals(capGrowth(200f),capGrowth(200f-wipe),0f)
    }
    @Test fun glyphContoursAndCounter(){
        // Two closed paths; equal fractions at x=0 and x=3 represent moveTo.
        val points=floatArrayOf(
            0f,0f,0f, .15f,10f,0f, .3f,10f,12f, .45f,0f,12f, .6f,0f,0f,
            .6f,3f,4f, .7f,7f,4f, .8f,7f,9f, .9f,3f,9f, 1f,3f,4f
        )
        assertEquals(listOf(0f,4f,9f,12f),weatherCuts(points,5f))
        assertEquals(listOf(0f,12f),weatherCuts(points,2f))
        assertEquals(listOf(0f,3f,7f,10f),weatherCuts(points,6f,false))
        assertTrue(weatherCuts(points,20f).isEmpty())
    }
}
