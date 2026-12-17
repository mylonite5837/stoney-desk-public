package desk.stoney

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class CoverFlowTest {
    @Test fun largeFrontAndFourOverlappingSleeves(){
        val spread=sleeveSpread(708f/402f)
        val centre=sleevePose(0f,spread)
        assertEquals(1f,centre.scale,0f)
        assertEquals(0f,centre.angle,0f)
        assertEquals(0f,centre.x,0f)
        val near=sleevePose(1f,spread)
        val outer=sleevePose(2f,spread)
        assertTrue(centre.scale>near.scale && near.scale>outer.scale)
        fun edge(p:SleevePose):Float {
            val theta=Math.toRadians(abs(p.angle).toDouble())
            val foreshortening=p.scale*sin(theta).toFloat()/2/FLOW_DEPTH
            val nearHeight=p.scale/(1-foreshortening)
            val farHeight=p.scale/(1+foreshortening)
            assertTrue(nearHeight<1f && nearHeight>1.30f*farHeight)
            return p.x+nearHeight*cos(theta).toFloat()/2
        }
        assertEquals(2f*flowCamera(390f),flowCamera(780f),.001f)
        assertEquals(390f*FLOW_DEPTH,flowCamera(390f)*72f,.001f)
        assertTrue(edge(near) in 0.70f..0.78f)
        assertTrue(edge(outer) in 0.82f..0.89f)
        assertEquals(-near.angle,sleevePose(-1f,spread).angle,0f)
        assertEquals(-outer.x,sleevePose(-2f,spread).x,0f)
        assertEquals(0f,sleevePose(3f,spread).fade,0f)
    }
    @Test fun exposedRegionsCanBeTapped(){
        for(w in listOf(1.48f,1.64f,1.76f,1.88f)){
            val spread=sleeveSpread(w)
            assertEquals(0,sleeveAt(.49f,spread))
            assertEquals(-1,sleeveAt(-.5f-.3f*spread,spread))
            assertEquals(2,sleeveAt(.5f+.85f*spread,spread))
            assertNull(sleeveAt(1f,spread))
        }
    }
    @Test fun snappingHonoursVelocityAndEnds(){
        assertEquals(8,flowLanding(8.19f,0f,6,10))
        assertEquals(9,flowLanding(8.19f,4f,6,10))
        assertEquals(7,flowLanding(7.69f,-3f,6,10))
        assertEquals(6,flowLanding(6f,-9f,6,10))
        assertEquals(10,flowLanding(10f,9f,6,10))
        assertEquals(0,flowLanding(0f,1f,0,0))
    }
}
