package desk.stoney

import org.junit.Assert.*
import org.junit.Test

class NativeMusicTest {
    @Test fun nativeClockUsesElapsedMillisAndNeverExtrapolatesUnknownOrPausedPositions(){
        assertEquals(7.0,nativePosition(4000,1000,3000,1.5f,true,10.0),.0001)
        assertEquals(4.0,nativePosition(4000,1000,3000,1f,false,10.0),.0001)
        assertEquals(0.0,nativePosition(-1,1000,3000,1f,true,10.0),.0001)
        assertEquals(9.0,nativePosition(9000,0,3000,1f,true,10.0),.0001)
        assertEquals(10.0,nativePosition(9000,1000,3000,1f,true,10.0),.0001)
        assertEquals(1.0,nativePosition(1000,9999,3000,1f,true,0.0),.0001)
    }

    @Test fun onlyKnownNeighboursCanBeSelected(){
        assertTrue(nativeTarget(3,1,"q:2:music","q:2:music"))
        assertTrue(nativeTarget(0,1,"q:3:a","q:3:a"))
        assertFalse(nativeTarget(0,1,"q:3:b","q:3:a"))
        assertFalse(nativeTarget(0,1,null,null))
        assertFalse(nativeTarget(2,2,"x","x"))
        assertFalse(nativeTarget(0,4,"x","x"))
        assertFalse(nativeTarget(0,-1,"x","x"))
    }
}
