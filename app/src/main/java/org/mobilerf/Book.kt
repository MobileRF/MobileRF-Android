package org.mobilerf

import android.content.Context
import androidx.compose.runtime.*
import org.json.JSONObject
import java.util.UUID

// A concert keeps a snapshot of its template, so later edits never change another show.
internal class Book(ctx:Context){
    private val prefs=ctx.getSharedPreferences("protocols",0)
    val base=builtin(ctx)
    val events=mutableStateMapOf("dongguan" to base)
    val templates=mutableStateMapOf(base.template to base)
    val sticks=mutableStateMapOf<String,Stick>()
    var activeId by mutableStateOf("dongguan")
        private set
    val active get()=events.getValue(activeId)
    init{
        for((k,v) in prefs.all)runCatching{
            val value=v as String
            when{
                k.startsWith("event.") -> events[k.drop(6)]=Show(value)
                k.startsWith("template.") -> templates[k.drop(9)]=Show(value)
                k.startsWith("stick.") -> JSONObject(value).let{sticks[k.drop(6)]=Stick(it.getString("event"),it.getString("name"),it.getInt("zone"))}
            }
        }
        prefs.getString("active",null)?.takeIf{it in events}?.let{activeId=it}
    }
    fun use(id:String){
        require(id in events)
        activeId=id
        prefs.edit().putString("active",id).apply()
    }
    fun save(show:Show,id:String?):String{
        require(id!="dongguan")
        val key=id?:UUID.randomUUID().toString()
        require(sticks.values.none{it.event==key && it.zone>show.groups}){"请先移除超出新区数的收藏"}
        prefs.edit().putString("event.$key",show.doc.toString()).apply()
        events[key]=show
        return key
    }
    fun template(s:Show){
        require(s.template !in templates){"模板名已使用，请修改 template"}
        prefs.edit().putString("template."+s.template,s.doc.toString()).apply()
        templates[s.template]=s
    }
    fun addStick(label:String,zone:Int){
        val key=UUID.randomUUID().toString()
        val entry=Stick(activeId,label.trim(),zone)
        val o=JSONObject().put("event",activeId).put("name",entry.name).put("zone",zone)
        prefs.edit().putString("stick.$key",o.toString()).apply()
        sticks[key]=entry
    }
    fun removeStick(key:String){
        sticks.remove(key)
        prefs.edit().remove("stick.$key").apply()
    }
    fun remove(id:String){
        require(id!=activeId&&id!="dongguan"&&sticks.values.none{it.event==id})
        events.remove(id)
        prefs.edit().remove("event.$id").apply()
    }
}
internal data class Stick(val event:String,val name:String,val zone:Int)
