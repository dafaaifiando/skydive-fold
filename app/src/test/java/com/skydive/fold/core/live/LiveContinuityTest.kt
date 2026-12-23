package com.skydive.fold.core.live
import com.skydive.fold.core.perception.*
import com.skydive.fold.core.fold.DisplayGeometry
import org.junit.Test
import org.junit.Assert.*

class LiveContinuityTest {
    private val rect=NodeRect(10,10,130,90)
    private val screen=ScreenSnapshot("app",List(110){UiNode(it,text="Item "+it+" abcdefg ".repeat(9),boundsPx=rect,boundsNorm=rect)},DisplayGeometry())
    private fun change(node:UiNode)=screen.copy(nodes=screen.nodes.toMutableList().apply {set(46,node)})
    private val middle=screen.nodes[46]
    @Test fun contentMiddle(){assertNotEquals(screen.stateFingerprint,change(middle.copy(text=middle.text+"9")).stateFingerprint)}
    @Test fun selectedMiddle(){assertNotEquals(screen.stateFingerprint,change(middle.copy(isSelected=true)).stateFingerprint)}
    @Test fun displayChange(){
        assertNotEquals(screen.stateFingerprint,screen.copy(geometry=DisplayGeometry(1968,2184)).stateFingerprint)
        assertNotEquals(screen.stateFingerprint,screen.copy(isKeyboardOpen=true).stateFingerprint)
    }
    @Test fun noTimestampNoise(){assertEquals(screen.stateFingerprint,screen.copy(timestampMs=13).stateFingerprint)}
    @Test fun motionWhileTalking(){
        assertTrue(LiveContinuity.due(1100,false,true,true,false,0,false))
        assertTrue(LiveContinuity.due(1100,false,false,true,false,0,false))
        assertTrue(LiveContinuity.due(1100,false,true,false,false,0,false))
    }
    @Test fun boundedQueue(){
        assertFalse(LiveContinuity.due(350,true,true,true,true,0,false))
        assertFalse(LiveContinuity.due(1100,true,true,true,true,250000,false))
        assertTrue(LiveContinuity.due(1250,true,true,true,true,0,false))
        assertFalse(LiveContinuity.due(1100,true,true,true,true,0,true))
        assertFalse(LiveContinuity.due(1100,false,false,false,false,0,false))
    }
    @Test fun stopWhenSettled(){
        assertFalse(LiveContinuity.shouldFinishWaiting("A","A","A"))
        assertFalse(LiveContinuity.shouldFinishWaiting("A","B","A"))
        assertTrue(LiveContinuity.shouldFinishWaiting("A","B","B"))
    }
    @Test fun refreshOnce(){
        assertTrue(LiveContinuity.canRefresh(true,false,true))
        assertFalse(LiveContinuity.canRefresh(false,false,true))
        assertFalse(LiveContinuity.canRefresh(true,true,true))
        assertFalse(LiveContinuity.canRefresh(true,false,false))
    }
    @Test fun noRepeatOnRiskOrUnknown(){
        for(reason in listOf("risk","risk_or_stale","not_confirmed","interrupted","protected","changed_app"))
            assertFalse(LiveContinuity.stalePoint("ACTION_BLOCKED_VISUAL: ("+reason+")"))
        assertTrue(LiveContinuity.stalePoint("ACTION_BLOCKED_VISUAL: (target_moved)"))
    }
    @Test fun readingIsNotATap(){
        val gate=TapOnce()
        assertTrue(gate.claim(3))
        assertFalse(LiveContinuity.attempted("UI_TREE_UPDATED: old"))
        gate.releaseBeforeDispatch(3)
        assertTrue(gate.claim(3))
        assertFalse(gate.claim(3))
        assertFalse(LiveContinuity.attempted("ACTION_BLOCKED_VISUAL: refresh"))
        assertTrue(LiveContinuity.attempted("OK"))
    }
}
