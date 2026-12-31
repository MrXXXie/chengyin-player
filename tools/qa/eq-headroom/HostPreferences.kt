package android.content

/** In-memory JVM-only adapter exposing only the preference operations exercised by DspStore. */
class Context {
    val applicationContext get() = this
    private val prefs=SharedPreferences()
    fun getSharedPreferences(name:String, mode:Int) = prefs
    companion object { const val MODE_PRIVATE=0 }
}
class SharedPreferences {
    private val values=HashMap<String,Any>()
    val all: Map<String, *> get() = values.toMap()
    fun getString(key:String,default:String?):String? = values[key] as? String ?: default
    fun getBoolean(key:String,default:Boolean):Boolean = values[key] as? Boolean ?: default
    fun getFloat(key:String,default:Float):Float = values[key] as? Float ?: default
    fun edit()=Editor()
    inner class Editor {
        private val pending=HashMap<String,Any>()
        fun putString(key:String,v:String)=apply{pending[key]=v}
        fun putBoolean(key:String,v:Boolean)=apply{pending[key]=v}
        fun putFloat(key:String,v:Float)=apply{pending[key]=v}
        fun apply(){values.putAll(pending)}
    }
}
