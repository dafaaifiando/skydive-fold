package com.skydive.fold.core.live

import com.skydive.fold.core.fold.DisplayGeometry
import com.skydive.fold.core.perception.*
import org.junit.Assert.*
import org.junit.Test

class WhatsAppRouteTest {
    private val wa="com.whatsapp"
    private val r=WhatsAppRoute
    private val original=ChatState(wa,5,"Dina","")
    private val box=NodeRect(1,3,30,50)
    private val title=UiNode(1,"Dina",viewId="conversation_contact_name",boundsPx=box,boundsNorm=box)
    private val input=title.copy(somId=2,viewId="entry",isEditable=true,text="Pagi")
    private val send=title.copy(somId=3,viewId="send",text="Kirim",isClickable=true)
    private val screen=ScreenSnapshot(wa,listOf(title,input,send),DisplayGeometry())
    private val start=r.capture(screen)
    private val now=original.copy(draft="Pagi")
    private fun select(raw:String,typed:String?=null)=r.select(raw,start,original,null,null,100,typed)
    @Test fun noEnterWhenFiltering(){for(app in listOf(wa,wa+".w4b"))assertFalse(r.imeSubmit(app,true))}
    @Test fun otherApps(){assertTrue(r.imeSubmit("com.example",true));assertFalse(r.imeSubmit("com.example",false))}
    @Test fun searchIcon(){
        assertTrue(r.searchButton(wa,send.copy(viewId="menuitem_search")))
        assertFalse(r.searchButton(wa,send))
        assertFalse(r.searchButton(wa,send.copy(viewId="search",windowPackage="other")))
    }
    @Test fun sendWithoutModelSpecificTool(){assertEquals("Halo",select("Kirim pesan ke Dina bilang Halo","Halo")?.body)}
    @Test fun noGeneratedSubstitution(){assertNull(select("Kirim pesan ke Dina bilang Halo","Hi"))}
    @Test fun namedMismatch(){assertNull(select("Kirim pesan ke Dian bilang Halo"))}
    @Test fun activeChat(){assertEquals("sugeng enjing",select("Kirim pesan sugeng enjing")?.body)}
    @Test fun noMissingContext(){assertNull(r.select("Kirim pesan Halo",null,original,null,null,100,null))}
    @Test fun changedChat(){assertNull(r.select("Kirim pesan Halo",start,original.copy(title="Dini"),null,null,100,null))}
    @Test fun cancelled(){assertNull(select("Kirim pesan halo batal"));assertNull(select("Jangan kirim pesan halo"))}
    @Test fun noSendFromSearchOrDraft(){assertNull(select("Cari pesan kirim pesan halo"));assertNull(select("Ketik pesan Halo"))}
    @Test fun directDraft(){assertEquals("Pagi",r.draft("Kirim draf ini",start,now)?.body)}
    @Test fun unchangedDraftOnly(){assertNull(r.draft("Kirim",start,now.copy(draft="Siang")));assertNull(r.draft("Kirim",start,original))}
    @Test fun noAccidentalDraft(){for(x in listOf("Kirim?","Bukan kirim","Jangan kirim","Apa isi draf ini"))assertNull(r.draft(x,start,now))}
    @Test fun noDraftWhenAmbiguous(){
        assertNull(r.capture(screen.copy(nodes=screen.nodes+title)))
        assertNull(r.capture(screen.copy(isFlagSecureDetected=true)))
        assertNull(r.capture(screen.copy(nodes=listOf(input,title)))?.draft)
    }
    @Test fun localCancel(){assertNull(r.draft("Kirim",start,now,SpokenMessage.Heard("batal",99),100))}
    @Test fun neverIgnoreUncertainModel(){assertNull(r.select("Kirim pesan Hai",start,original,SpokenMessage.Reading("uncertain","","Hai"),null,100,null))}
}
