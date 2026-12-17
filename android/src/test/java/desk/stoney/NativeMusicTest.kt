package desk.stoney

import org.junit.Assert.*
import org.junit.Test

class NativeMusicTest {
    @Test fun matchNeteaseQueueWithoutActiveId(){
        val ids=List(57){(it+100).toLong()}
        val songs=List(57){"song$it"}
        assertEquals(5,sleeveCenter(ids,songs,-1L,"song5"))
        assertEquals(6,sleeveCenter(ids,songs,105L,"song6"))
        assertEquals(-1,sleeveCenter(ids,songs,null,null))
        assertEquals(-1,sleeveCenter(ids,songs,null,"unknown"))
        val repeats=songs.toMutableList().apply{set(12,"song5")}
        assertEquals(-1,sleeveCenter(ids,repeats,null,"song5"))
        assertEquals(12,sleeveCenter(ids,repeats,112L,"song5"))
        assertEquals(-1,sleeveCenter(ids.toMutableList().apply{set(11,105)},songs,null,"song5"))
    }
    @Test fun locateWhenBothRawFieldsDiffer(){
        val list=List(57){SleeveTrack("song:"+it,"曲目 "+it,"歌手 - 专辑")}
        assertEquals(5,locateTrack(list,"5",emptyList(),"").index)
        assertEquals(5,locateTrack(list,"missing",listOf("曲目５"),"歌手").index)
        val repeated=list+SleeveTrack("new","曲目5","别人")
        assertEquals(5,locateTrack(repeated,"unknown",listOf("曲目5"),"歌手").index)
        assertEquals(-1,locateTrack(repeated,"unknown",listOf("曲目5"),"").index)
        assertEquals(-1,locateTrack(list,null,listOf("曲目"),"").index)
        assertNull(songNumber("playlist:52"))
    }
    @Test fun coversUseOnlyEncryptedMusicHosts(){
        assertEquals("https://p1.music.126.net/a.jpg",albumUrl("http://p1.music.126.net/a.jpg").toString())
        for(raw in listOf("https://music.126.net.example/a","https://127.0.0.1/a","file:///a",
            "https://user@p1.music.126.net/a","https://music.163.com:8181/a"))assertNull(albumUrl(raw))
    }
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
        assertTrue(nativeTarget(0,4,"x","x"))
        assertFalse(nativeTarget(0,-1,"x","x"))
    }
}
