package app.aaps.plugins.dexcomg6.store

/**
 * The small private key-value file this driver keeps for one transmitter.
 *
 * It is not the application's settings screen. The auth token and the peripheral id stay
 * here. On Android this is a private `SharedPreferences` file. On iOS it is a private
 * `NSUserDefaults` suite. A value written on one platform is the same value read back.
 *
 * A null string removes the key, the same as `SharedPreferences`.
 */
interface G6Prefs {

    fun getString(key: String): String?

    fun getLong(key: String, defaultValue: Long): Long

    fun getInt(key: String, defaultValue: Int): Int

    fun getBoolean(key: String, defaultValue: Boolean): Boolean

    fun contains(key: String): Boolean

    /** Applies every change from [block] together. */
    fun edit(block: Editor.() -> Unit)

    interface Editor {
        fun putString(key: String, value: String?)
        fun putLong(key: String, value: Long)
        fun putInt(key: String, value: Int)
        fun putBoolean(key: String, value: Boolean)
        fun remove(key: String)
        fun clear()
    }
}
