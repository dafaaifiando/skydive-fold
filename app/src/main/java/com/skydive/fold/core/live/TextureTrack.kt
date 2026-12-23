package com.skydive.fold.core.live

import kotlin.math.*

/** Track local contrast independent of hue. A second equally good match means no tap. */
internal object TextureTrack {
    private fun luma(f:VisionFrame,x:Int,y:Int): Int {
        val c=f.at(x,y)
        return ((c shr 16 and 255)*77+(c shr 8 and 255)*150+(c and 255)*29) shr 8
    }

    // Sample a normalised grid on the object, as well as both sides of the outline.
    fun consistent(a:VisionFrame, source:Spot,b:VisionFrame,target:Spot): Boolean {
        if(!a.compatible(b))return false
        fun sample(f:VisionFrame,s:Spot,i:Int,j:Int):Int =
            luma(f,(s.x+i*s.w/24).coerceIn(0,f.w-1),(s.y+j*s.h/16).coerceIn(0,f.h-1))
        var edges=0; var faults=0;var inside=0; var mismatched=0
        for(j in -9..9 step 2)for(i in -13..13 step 2){
            val u=sample(a,source,i,j)
            val v=sample(b,target,i,j)
            if(abs(i)<12 && abs(j)<8){
                inside++
                if(abs(u-v)>55)mismatched++
            }
            val k=if(i>=0)i-2 else i+2
            val m=if(j>=0)j-2 else j+2
            val p=u-sample(a,source,k,m)
            val q=v-sample(b,target,k,m)
            if(max(abs(p),abs(q))>42){
                edges++
                if(abs(p-q)>62)faults++
            }
        }
        return mismatched*5<=inside && (edges<6 || faults*2<=edges)
    }

    /** Secondary coordinate lock. Compare a signed luminance pattern with the local mean.
     * This also follows monochrome targets when the hue of the app theme changes. */
    fun match(ref:VisionFrame,image:VisionFrame,x:Int,y:Int,rx:Int,ry:Int):Pair<Int,Int>? {
        if(!image.compatible(ref)|| x !in 12 until ref.w-12||y !in 12 until ref.h-12)return null
        val n=49
        val patch=IntArray(n){luma(ref,x+(it%7-3)*4,y+(it/7-3)*4)}
        val mean=patch.sum()/n
        val offsets=patch.indices.sortedByDescending { abs(patch[it]-mean) }
        if(offsets.count{abs(patch[it]-mean)>28}<5)return null
        // Anchor to a low-contrast sample to reject mismatches early.
        val origin=offsets.last()
        val ax=(origin%7-3)*4; val ay=(origin/7-3)*4
        val dx=IntArray(n){(offsets[it]%7-3)*4}
        val dy=IntArray(n){(offsets[it]/7-3)*4}
        val val0=IntArray(n){patch[offsets[it]]-patch[origin]}
        fun error(cx:Int,cy:Int,cap:Int):Int {
            val base=luma(image,cx+ax,cy+ay)
            var sum=0
            for(i in 0 until n){
                sum+=min(88,abs(luma(image,cx+dx[i],cy+dy[i])-base-val0[i]))
                if(sum>cap)break
            }
            return sum
        }
        val xa=max(12,x-rx); val xb=min(ref.w-13,x+rx)
        val ya=max(12,y-ry); val yb=min(ref.h-13,y+ry)
        var best=540;var bx=-1;var by=-1
        for(j in ya..yb)for(i in xa..xb){
            val score=error(i,j,best)
            if(score<best){bx=i;by=j;best=score}
        }
        if(bx<0)return null
        for(j in ya..yb)for(i in xa..xb){
            if(abs(i-bx)+abs(j-by)>8 && error(i,j,best+245)<=best+245)return null
        }
        return bx to by
    }
}
