package com.skydive.fold.core.live
import com.skydive.fold.core.perception.*
import org.junit.Assert.*
import org.junit.Test
class TurnProgressTest {
    private val progress=TurnProgress()
    private val ok="Ketuk label -> OK.\nLayar berubah"
    private val request="Tekan Opsi lalu cari ukuran besar kemudian pilih ukuran itu"
    private val box=NodeRect(0,10,500,50)
    private val button=UiNode(2,"Opsi",isClickable=true,boundsPx=box,boundsNorm=box)
    @Test fun keepNext(){
        assertEquals("cari ukuran besar lalu pilih ukuran itu",progress.next(1,request,"tap_element",ok))
        assertEquals("pilih ukuran itu",progress.next(1,request,"tap_xy",ok))
        assertNull(progress.next(1,request,"tap_xy",ok))
    }
    @Test fun noInventedTasks(){
        assertNull(progress.next(2,"Tekan Opsi","tap_element",ok))
        assertNull(progress.next(3,"Ketik pesan halo lalu tekan Budi","tap_element",ok))
        assertNull(progress.next(4,"Buka video lalu klik jika sesuai","tap_element",ok))
    }
    @Test fun refreshDoesNotConsume(){
        assertNull(progress.next(1,request,"tap_element","UI_TREE_UPDATED:"))
        assertNull(progress.next(1,request,"tap_element","ACTION_BLOCKED_VISUAL"))
        assertNull(progress.next(1,request,"inspect_screen",ok))
        assertEquals("cari ukuran besar lalu pilih ukuran itu",progress.next(1,request,"tap_element",ok))
    }
    @Test fun newTurn(){
        progress.next(1,request,"tap_element",ok)
        assertEquals("cari ukuran besar lalu pilih ukuran itu",progress.next(2,request,"tap_element",ok))
    }
    @Test fun uniqueLabel(){
        assertEquals(button,TurnProgress.bySpokenLabel(listOf(button),"OPSI",request))
        assertNull(TurnProgress.bySpokenLabel(listOf(button,button.copy(somId=8)),"Opsi",request))
        assertNull(TurnProgress.bySpokenLabel(listOf(button.copy(isDisabled=true)),"Opsi",request))
        assertNull(TurnProgress.bySpokenLabel(listOf(button),"Opsi","Klik menu"))
    }
}
class TaskHistoryTest {
    private val state=TaskHistory()
    @Test fun readsRetainActions(){
        state.record(1,"tap_element","Ketuk tombol -> OK.",true)
        val after=state.record(1,"inspect_screen","content",false)
        assertTrue(after.contains("tap_element=accepted"))
        assertTrue(after.contains("inspeksi beruntun=1"))
        assertFalse(after.contains("content"))
    }
    @Test fun newTurnClearsHistory(){
        state.record(1,"tap_xy","Ketuk tombol -> OK.",true)
        assertFalse(state.record(2,"inspect_screen","",false).contains("tap_xy"))
    }
    @Test fun noConnectorNeeded(){
        assertTrue(TaskHistory.eligible("Geser ke bawah cari profil toko pilih ulasan terbaru"))
        assertFalse(TaskHistory.eligible("Kirim pesan halo"))
        assertFalse(TaskHistory.eligible("jangan klik apa pun"))
    }
    @Test fun repeatedAttemptsAreRecorded(){
        repeat(2){state.record(1,"tap_xy","Gagal",false)}
        val after=state.record(1,"tap_xy","Klik -> OK",true)
        assertEquals(2,Regex("failed").findAll(after).count())
        assertTrue(after.contains("accepted"))
    }
}
