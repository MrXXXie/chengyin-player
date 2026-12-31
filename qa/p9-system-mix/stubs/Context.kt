package android.content
open class Intent
class IntentFilter(val action:String)
abstract class BroadcastReceiver{abstract fun onReceive(c:Context,i:Intent)}
open class Context{
 val contentResolver=Resolver(); val stores=mutableMapOf<String,Prefs>();var group="speaker";val receivers=mutableListOf<BroadcastReceiver>()
 fun getSharedPreferences(k:String,mode:Int)=stores.getOrPut(k){Prefs()}
 fun registerReceiver(r:BroadcastReceiver,f:IntentFilter,flags:Int){receivers+=r}
 fun unregisterReceiver(r:BroadcastReceiver){receivers.remove(r)}
 companion object{const val RECEIVER_NOT_EXPORTED=4}
}
class Prefs{val values=mutableMapOf<String,Number>();fun getInt(k:String,v:Int)=values[k]?.toInt()?:v; fun getFloat(k:String,v:Float)=values[k]?.toFloat()?:v}
class Resolver { fun openAssetFileDescriptor(uri:android.net.Uri, mode:String):Asset? = error("Android I/O is not exercised") }
class Asset(val fileDescriptor:java.io.FileDescriptor,val startOffset:Long,val declaredLength:Long):AutoCloseable {override fun close(){}}
