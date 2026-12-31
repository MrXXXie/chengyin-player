package dev.localaudio.player.audio
object UsbDirectStore{data class S(val enabled:Boolean=false,val active:Boolean=false);var state=S();fun snapshot()=state}