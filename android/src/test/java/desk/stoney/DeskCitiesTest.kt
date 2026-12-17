package desk.stoney

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class DeskCitiesTest {
    @Test fun offlineIncludesAliasesAndValidTimeZones(){
        val places=localCities("")
        assertEquals("北京",places.first().name)
        assertEquals("上海",localCities("上海市").single().name)
        assertEquals("纽约",localCities("new york").single().name)
        assertEquals("佛罗伦萨",localCities("fiRENze").single().name)
        val rome=ZoneId.of(localCities("Florence").single().zone)
        assertEquals(3600,rome.rules.getOffset(Instant.parse("2026-01-02T12:00:00Z")).totalSeconds)
        assertEquals(7200,rome.rules.getOffset(Instant.parse("2026-07-02T12:00:00Z")).totalSeconds)
        assertTrue(places.any{it.latitude<0 && it.longitude<0})
        assertTrue(runCatching{DeskCity("错误坐标",91.0,2.0,"UTC")}.isFailure)
    }
    @Test fun locationGridAndAutomaticRetry(){
        assertEquals(30.6,weatherGrid(30.593),.0001)
        assertEquals(-73.9,weatherGrid(-73.932),.0001)
        assertEquals(60_000L,weatherRetryMs(1))
        assertEquals(120_000L,weatherRetryMs(2))
        assertEquals(1800_000L,weatherRetryMs(40))
    }
    @Test fun weatherSymbolsPreserveRainAndSnow(){
        assertEquals("snow",weatherFromCode(-1,85,true).symbol)
        assertEquals("rain",weatherFromCode(8,63,true).symbol)
        assertEquals("storm",weatherFromCode(24,95,false).symbol)
        assertEquals("moon",weatherFromCode(4,0,false).symbol)
        assertEquals("sun",weatherFromCode(4,0,true).symbol)
    }
}
