package com.skydive.fold.ui.overlay

import kotlin.math.roundToInt

/** Keep the pointer tip on the destination, moving its body into free space. */
internal object CursorDock {
    const val CONTROL_DP = 48
    const val ART_DP = 38
    const val PIVOT_DP = 3.8f
    const val INNER_DP = 7f
    data class Axis(val origin:Int, val tip:Float, val flip:Boolean)
    fun axis(target:Float, screen:Int, control:Int, density:Float):Axis {
        val span=screen.coerceAtLeast(1)
        val width=control.coerceIn(1,span)
        val x=target.coerceIn(0f,span.toFloat())
        val gap=(INNER_DP*density).coerceIn(0f,width*.5f)
        val reverse=x+width-gap>span && x>=span*.5f
        val left=(x-(if(reverse) width-gap else gap)).roundToInt().coerceIn(0,span-width)
        val pad=(PIVOT_DP*density).coerceIn(0f,width*.5f)
        val tip=(x-left).coerceIn(pad,width-pad)
        return Axis(left,tip,reverse)
    }
}
