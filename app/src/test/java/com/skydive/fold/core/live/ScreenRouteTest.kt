package com.skydive.fold.core.live

import com.skydive.fold.core.fold.DisplayGeometry
import com.skydive.fold.core.perception.*
import org.junit.Assert.*
import org.junit.Test

class ScreenRouteTest {
    private val box = NodeRect(100, 420, 880, 520)
    private val node = UiNode(6, "Lanjutkan", isClickable=true, boundsPx=box, boundsNorm=box)
    private val screen = ScreenSnapshot("example", listOf(node), DisplayGeometry(), 100L, "img")
    private fun find(vararg nodes: UiNode) =
        ScreenRoute.unique(screen.copy(nodes=nodes.toList()),"Lanjutkan",350L)
    private val batch = BatchInspection()
    private fun remember() = batch.remember(screen,false,"result",120L)
    private fun read(at:Long=130L) = batch.consume("inspect_screen",false,screen,at)

    @Test fun exactText() {
        assertSame(node,ScreenRoute.unique(screen,"  LANJUTKAN ",500))
        assertNull(ScreenRoute.unique(screen,"Lanjut",500))
    }
    @Test fun canUseDescription() {
        val icon=node.copy(text="",contentDescription="Lanjutkan")
        assertSame(icon,find(icon))
    }
    @Test fun noIdGuess() {
        assertNull(find(node.copy(text="",viewId="Lanjutkan")))
        assertNull(ScreenRoute.unique(screen,"",350))
    }
    @Test fun duplicatedNamesRequireMarker() {
        assertNull(find(node,node.copy(somId=7)))
        assertNull(find(node,node.copy(somId=7,text="",contentDescription="lanjutkan")))
    }
    @Test fun staleOrClockJump() {
        assertNull(ScreenRoute.unique(screen,node.text,1901))
        assertNull(ScreenRoute.unique(screen,node.text,99))
    }
    @Test fun protectedOrMissing() {
        assertNull(ScreenRoute.unique(screen.copy(isFlagSecureDetected=true),node.text,350))
        assertNull(ScreenRoute.unique(screen.copy(screenshotBase64Jpeg=null),node.text,350))
    }
    @Test fun disabledOrEditable() {
        for (n in listOf(node.copy(isDisabled=true),node.copy(isPassword=true),
            node.copy(isEditable=true),node.copy(isClickable=false),node.copy(isAggregatedCard=true)))
            assertNull(find(n))
    }
    @Test fun foreignPackageOrOffscreen() {
        assertNull(find(node.copy(windowPackage="other")))
        assertNull(find(node.copy(boundsPx=NodeRect(1400,50,1630,110))))
    }
    @Test fun onlyOneInBatch() {
        remember();assertEquals("result",read());assertNull(read())
    }
    @Test fun sameTreeDifferentPixelsNeverShared() {
        remember();assertNull(batch.consume("inspect_screen",false,screen.copy(screenshotBase64Jpeg="changed"),130))
    }
    @Test fun actionBreaksSharing() {
        remember();assertNull(batch.consume("tap_element",false,screen,130));assertNull(read())
    }
    @Test fun launcherRequestsStaySeparate() {
        remember();assertNull(batch.consume("inspect_screen",true,screen,130))
    }
    @Test fun noSharingAcrossTurnsOrLateCalls() {
        remember();assertNull(BatchInspection().consume("inspect_screen",false,screen,130))
        assertNull(read(201))
    }
    @Test fun noProtectedReuse() {
        val protected=screen.copy(isFlagSecureDetected=true)
        batch.remember(protected,false,"result",120)
        assertNull(batch.consume("inspect_screen",false,protected,130))
    }
    @Test fun latestResultKeepsOriginalGoalAndActionHistory() {
        val history=TaskHistory()
        history.record(4,"tap_element","Ketuk -> OK.",true)
        val summary=history.record(4,"inspect_screen","screen",false)
        val text=ClassicSession.context("Buka lalu bacakan",summary,"Judul baru")
        assertTrue(text.contains("Buka lalu bacakan") && text.contains("tap_element=accepted") && text.contains("Judul baru"))
    }
}
