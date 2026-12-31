package android.content

/** Host-only stub of the Android SharedPreferences surface used by PlaylistStore. */
interface SharedPreferences {
    val all: Map<String, *>
    fun edit(): Editor
    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }
}
