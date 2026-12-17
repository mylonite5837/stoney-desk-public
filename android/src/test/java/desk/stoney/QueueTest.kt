package desk.stoney

import org.junit.Assert.*
import org.junit.Test

class QueueTest {
    private val tracks=(0..4).map{ QueueItem(it,"id$it","曲目$it","歌手") }
    private fun track(index:Int) = Song(title="曲目$index",trackId="id$index",queueIndex=index,
        queueLength=8,version=3,sampled=23000)
    @Test fun picksByAbsoluteIndexOnlyAfterIdentityCheck(){
        val playing=track(2).withWindow(QueueWindow(2,8,"a",tracks))
        assertEquals(Command("play-at",0.0,"id0"),playing.pick(0.0))
        assertEquals(Command("play-at",4.0,"id4"),playing.pick(4.0))
        listOf(-1.0,2.0,Double.NaN,Double.POSITIVE_INFINITY,3.14,5.0).forEach{assertNull(playing.pick(it))}
        assertNull(playing.copy(version=2).pick(4.0))
        assertNull(playing.copy(queue=emptyList()).pick(1.0))
        assertNull(playing.copy(queueLength=3).pick(3.0))
    }
    @Test fun stateAndThumbnailRequestsCanFinishOutOfOrder(){
        val window=QueueWindow(2,8,"a",tracks)
        val playing=track(2).withWindow(window)
        assertEquals(5,playing.queue.size)
        assertEquals(5,track(2).keepNeighbours(playing).queue.size)
        val next=track(3).keepNeighbours(playing)
        assertEquals(listOf(0,1,2,3,4),next.queue.map{it.index})
        assertSame(next,next.withWindow(window))
        val shuffled=track(2).copy(trackId="new")
        assertSame(shuffled,shuffled.withWindow(window))
        assertSame(shuffled,shuffled.keepNeighbours(playing))
        assertSame(playing,playing.withWindow(window.copy(tracks=tracks+tracks.first())))
        assertSame(playing,playing.withWindow(window.copy(total=2)))
    }
    @Test fun overridesChangeOnlyTheEffect(){
        assertEquals("off",weatherEffect("auto",null))
        assertEquals("rain",weatherEffect("auto",Weather(8,"storm","雷雨")))
        assertEquals("snow",weatherEffect("auto",Weather(-2,"snow","雪")))
        assertEquals("off",weatherEffect("off",Weather(-2,"snow","雪")))
        assertEquals("snow",weatherEffect("snow",null))
        assertEquals("rain",weatherEffect("rain",Weather(15,"sun","晴")))
    }
}
