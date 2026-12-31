package dev.localaudio.player.data
import android.content.Context
import kotlinx.coroutines.delay
object HeadphoneLibrary{suspend fun find(c:Context,k:String):String?{ if(k=="slow")delay(150);return if(k=="missing")null else k}}

// Personal files resolve only inside the app store; host command tests use no personal data.
object UserEqFiles{fun find(c:Context,k:String):String?=null}
