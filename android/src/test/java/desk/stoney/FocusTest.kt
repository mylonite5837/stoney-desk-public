package desk.stoney

import org.junit.Assert.*
import org.junit.Test

class FocusTest {
    @Test fun elapsedTiming(){
        val t=WorkTimer().play(100L)
        assertEquals(3L,t.seconds(3200L))
        val paused=t.pause(3200L)
        assertEquals(3100L,paused.elapsed(71200L))
        assertEquals(4L,paused.play(71200L).seconds(72100L))
        assertEquals(0L,paused.reset().seconds(71000L))
        assertEquals("01:01:02",timerText(3662L))
    }
    @Test fun countdownRounding(){
        val t=WorkTimer(kind=TimerKind.DOWN,work=1).play(1L)
        assertEquals(60L,t.seconds(2L))
        assertEquals(1L,t.seconds(60000L))
        assertEquals(0L,t.seconds(60001L))
        assertEquals(TimerState.DONE,t.pause(60001L).status)
        assertEquals(60L,t.tick(60001L).play(65000L).seconds(65000L))
    }
    @Test fun tomatoBreakAndLongSleep(){
        val t=WorkTimer(kind=TimerKind.POMODORO,work=25,rest=5).play(0L)
        assertFalse(t.onBreak(1499999L))
        assertTrue(t.onBreak(1500000L))
        assertEquals(300L,t.seconds(1500000L))
        assertEquals(120L,t.pause(1680000L).seconds(9999990L))
        assertEquals(TimerState.DONE,t.tick(9999990L).status)
        assertEquals(0L,t.seconds(9999990L))
    }

    @Test fun timerSliderHasDetentsAndSwipeMovesOneStep(){
        assertEquals(TimerKind.POMODORO,selectTimerMode(TimerKind.UP,1.7f,true))
        assertEquals(TimerKind.DOWN,selectTimerMode(TimerKind.UP,1.7f,false))
        assertEquals(TimerKind.DOWN,selectTimerMode(TimerKind.DOWN,.75f,false))
        assertEquals(TimerKind.UP,selectTimerMode(TimerKind.DOWN,.5f,false))
        assertEquals(TimerKind.POMODORO,selectTimerMode(TimerKind.POMODORO,4f,false))
    }
    @Test fun timerRetainsHourSlotsDuringCountdown(){
        val countdown=WorkTimer(kind=TimerKind.DOWN,work=60).play(0L)
        assertEquals("01:00:00",countdown.display(0L))
        assertEquals("00:59:59",countdown.display(1000L))
        assertEquals("00:00:00",countdown.tick(3600000L).display(3600000L))
        val tomato=WorkTimer(kind=TimerKind.POMODORO,work=60,rest=5).play(0L)
        assertEquals("05:00",tomato.display(3600000L))
    }
}
