package org.json
// Minimal in-memory serialization shim for state-machine tests, not an Android/provider emulator.
private object Tokens {
    val objects=mutableMapOf<String,Map<String,Any?>>()
    val arrays=mutableMapOf<String,List<Any?>>()
    fun id()=java.util.UUID.randomUUID().toString()
}
class JSONObject {
    private val data:MutableMap<String,Any?>
    constructor() { data=mutableMapOf() }
    constructor(value:String) { data=Tokens.objects[value]?.toMutableMap() ?: error("invalid object") }
    fun put(k:String,v:Any?)=apply { data[k]=v }
    fun getString(k:String)=data[k] as String
    fun optString(k:String,d:String="")=data[k] as? String ?: d
    fun optBoolean(k:String,d:Boolean=false)=data[k] as? Boolean ?: d
    fun optInt(k:String,d:Int=0)=(data[k] as? Number)?.toInt() ?: d
    fun optLong(k:String,d:Long=0L)=(data[k] as? Number)?.toLong() ?: d
    fun optJSONArray(k:String)=data[k] as? JSONArray
    fun has(k:String)=data.containsKey(k)
    fun remove(k:String)=data.remove(k)
    override fun toString():String { val id=Tokens.id(); Tokens.objects[id]=data.toMap(); return id }
}
class JSONArray {
    private val values:MutableList<Any?>
    constructor() { values=mutableListOf() }
    constructor(items:Collection<Any?>) { values=items.toMutableList() }
    constructor(value:String?) { values=if(value==null || value=="[]") mutableListOf() else Tokens.arrays[value]?.toMutableList() ?: error("invalid array") }
    fun put(v:Any?)=apply { values+=v }
    fun length()=values.size
    fun getJSONObject(i:Int)=values[i] as JSONObject
    fun optLong(i:Int,d:Long=0L)=(values.getOrNull(i) as? Number)?.toLong() ?: d
    override fun toString():String { val id=Tokens.id(); Tokens.arrays[id]=values.toList(); return id }
}
