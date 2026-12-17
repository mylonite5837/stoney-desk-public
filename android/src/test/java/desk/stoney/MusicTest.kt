package desk.stoney

import org.junit.Test
import org.junit.Assert.*

class MusicTest {
    @Test fun longNamesCannotMovePlaybackControls(){
        val samples=listOf("A Walk","在夏天结束以前\n再去一次海边","長".repeat(600),
            "Title / 创作者 / 混音版 – ".repeat(300), "🎹".repeat(100), "a".repeat(4000))
        for((h,w) in listOf(320f to 225f,520f to 320f,800f to 553f,1024f to 710f,2032f to 1400f)){
            val slots=musicLanes(h,w)
            assertTrue(slots.controls>=48f)
            assertTrue(slots.transportGap>=14f && slots.transportGap>=slots.controls*.20f)
            assertTrue(slots.controls*3<=w)
            assertTrue(slots.height<=.84f*h)
            assertTrue(slots.cover>0 && slots.cover<=w)
            assertTrue(2f * .94f * slots.title / 2 < slots.title)
            assertTrue(.94f * slots.artist < slots.artist)
            for(s in samples){
                assertTrue(trackLabel(s).length<=2048)
                assertFalse(trackLabel(s).contains('\n'))
            }
        }
    }
    @Test fun lineTiming(){
        val times=listOf(1.0,2.0,3.0,3.0,6.0)
        assertEquals(-1,activeLine(emptyList(),0.0))
        assertEquals(-1,activeLine(times,0.8))
        assertEquals(1,activeLine(times,2.99))
        assertEquals(3,activeLine(times,3.0))
        assertEquals(4,activeLine(times,12.5))
    }
}
