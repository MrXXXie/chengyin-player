package android.os
object SystemClock {var now:()->Long = {0L};fun uptimeMillis()=now()}
