package desk.stoney

import org.junit.Assert.*
import org.junit.Test

class SessionProbeTest {
    @Test fun onlyCategoriesAreReturnedForUntrustedPlayerText() {
        assertEquals("未知",probeCategory("private.player.12345 用户私有文本"))
        assertEquals("播放队列",probeCategory("current_queue_id=98765"))
        assertEquals("歌单",probeCategory("com.example.PLAY_LIST.action"))
        assertEquals("喜欢或收藏",probeCategory("com.example.action.like 喜欢此音乐"))
        assertEquals("不喜欢",probeCategory("com.example.dislike 不喜欢"))
        assertEquals("随机播放",probeCategory("RANDOM_SHUFFLE"))
        assertEquals("歌词",probeCategory("隐藏歌词"))
    }

    @Test fun ignoreInitialPartialAndDuplicateMetadataEvents() {
        assertFalse(probeSongChanged(null,"a",null,"First"))
        assertFalse(probeSongChanged("a","a","First","First (new caption)"))
        assertFalse(probeSongChanged("a",null,"First","Next"))
        assertFalse(probeSongChanged(null,"a","First","Next"))
        assertTrue(probeSongChanged("a","b","First","First"))
        assertTrue(probeSongChanged(null,null,"First","Next"))
        assertFalse(probeSongChanged(null,null,"First",""))
    }
}
