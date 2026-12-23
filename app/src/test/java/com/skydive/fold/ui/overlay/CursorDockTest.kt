package com.skydive.fold.ui.overlay

import org.junit.Assert.*
import org.junit.Test

class CursorDockTest {
    @Test fun preservesTouchArea(){
        assertEquals(48,CursorDock.CONTROL_DP)
        assertEquals(38,CursorDock.ART_DP)
    }
    @Test fun centerRemainsAtTap(){
        val p=CursorDock.axis(525.25f,1080,126,2.625f)
        assertEquals(525.25f,p.origin+p.tip,.01f)
        assertFalse(p.flip)
    }
    @Test fun nearRightFlipsWithoutReturningHome(){
        val p=CursorDock.axis(1056f,1080,126,2.625f)
        assertTrue(p.flip)
        assertEquals(1056f,p.origin+p.tip,.01f)
    }
    @Test fun nearBottomMatchesTarget(){
        val p=CursorDock.axis(2490f,2520,126,2.625f)
        assertTrue(p.flip)
        assertEquals(2490f,p.origin+p.tip,.01f)
    }
    @Test fun repeatsAreStationary(){
        val position=CursorDock.axis(1225.75f,2520,126,2.625f)
        repeat(100){ assertEquals(position,CursorDock.axis(position.origin+position.tip,2520,126,2.625f)) }
    }
    @Test fun foldAndRotationStayOnScreen(){
        for(length in listOf(1080,2520,1968,2184,720,1200)){
            for(d in listOf(1f,2.625f,3.5f)){
                val width=(d*48).toInt()
                for(i in -1..1001){
                    val pos=i*length/1000f
                    val a=CursorDock.axis(pos,length,width,d)
                    assertTrue(a.origin in 0..length-width)
                    assertTrue(a.tip in 0f..width.toFloat())
                    val wanted=pos.coerceIn(d*CursorDock.PIVOT_DP,length-d*CursorDock.PIVOT_DP)
                    assertEquals(wanted,a.origin+a.tip,.01f)
                    assertEquals(a.flip,a.tip>width/2f)
                }
            }
        }
    }
    @Test fun tinyWindowCanStillBeLaidOut(){
        assertEquals(0,CursorDock.axis(10f,8,126,2.625f).origin)
    }
}
