package desk.stoney

import org.junit.Assert.*
import org.junit.Test

class MediaReportTest {
    private val normal=QueueEvidence(size=5,queueFailed=false,hasState=true,jump=true,
        activeKnown=true,activeIndex=2,invalidIds=0,duplicates=0,matchedSession=true,
        prepared=4,loaded=4,consistent=true)

    private fun verdict(e:QueueEvidence,part:String) {
        val result=assessQueue(e)
        assertTrue(result.headline,result.headline.contains(part))
        assertFalse(result.success)
    }

    @Test fun noListAndFailedReadAreNotEquivalent() {
        verdict(normal.copy(size=null,queueFailed=true),"读取失败")
        verdict(normal.copy(size=null,jump=false),"未提供播放队列")
        verdict(normal.copy(size=0),"队列为空")
        verdict(normal.copy(size=1),"只有一首")
    }

    @Test fun separateStateAndTransportFromPosition() {
        verdict(normal.copy(hasState=false,jump=false),"缺少播放状态")
        verdict(normal.copy(jump=false,consistent=false,prepared=0,loaded=0),"未声明按曲目跳转")
        verdict(normal.copy(jump=false,matchedSession=false),"正在变化")
        verdict(normal.copy(activeKnown=false,activeIndex=-1),"缺少当前队列编号")
        verdict(normal.copy(activeIndex=-1),"不在队列")
        verdict(normal.copy(duplicates=1),"重复")
        verdict(normal.copy(invalidIds=1),"缺失")
    }

    @Test fun preparedSleevesAreIndependentFromLoadedArtwork() {
        assertTrue(assessQueue(normal).success)
        assertTrue(assessQueue(normal.copy(activeIndex=0,prepared=2,loaded=2)).success)
        verdict(normal.copy(loaded=0),"缺图")
        verdict(normal.copy(matchedSession=false),"尚未同步")
        verdict(normal.copy(consistent=false),"尚未同步")
    }

    @Test fun copyContainsEveryVisibleSectionAndVerdict() {
        val result=assessQueue(normal)
        val report=MediaReport(result.headline,result.detail,listOf(
            "播放队列" to listOf("原始播放队列" to "5 首"),
            "控制能力" to listOf("按曲目跳转" to "支持")
        ))
        val copied=report.shareText()
        for(text in listOf(result.headline,result.detail,"播放队列","5 首","控制能力","按曲目跳转","支持"))
            assertTrue(copied.contains(text))
    }
}
