package desk.stoney

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class NavigationTest {
    @Test fun manualAndAutomaticChanges(){
        val photo=Page().select("photo")
        val playing=photo.select("world").onPlay(true)
        assertEquals("desk",playing.mode)
        assertEquals("music",playing.widget)
        assertEquals(playing,playing.idle(false,false,299999))
        assertEquals(playing,playing.idle(true,false,300001))
        assertEquals(playing,playing.idle(false,true,300001))
        assertEquals(photo,playing.idle(false,false,300000))
        assertEquals(photo,photo.onPlay(false))
        assertEquals("focus",photo.select("focus").onPlay(true).overlay)
        for(id in faces)assertEquals(id,cycle(faces,cycle(faces,id,-1),1))
    }
    @Test fun schedule(){
        val now=LocalDateTime.of(2026,12,17,8,30)
        val rule=SceneRule(days=setOf(4),scene="world",chargingOnly=true)
        val prefs=DeskPrefs(rules=listOf(rule))
        assertNull(ruleAt(now.plusDays(1),prefs,true,Page(),false))
        assertNull(ruleAt(now,prefs,false,Page(),false))
        assertNull(ruleAt(now,prefs.copy(pinned=true),true,Page(),false))
        assertNull(ruleAt(now,prefs,true,Page().select("focus"),false))
        assertEquals(rule,ruleAt(now,prefs,true,Page(),false))
        assertEquals("world",ruleAt(now,prefs.copy(rules=listOf(rule.copy(interrupt=true))),
            true,Page().select("player"),true)?.scene)
    }
}
