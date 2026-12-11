package app.aaps.plugins.dexcomg6.store

import android.content.Context
import android.content.SharedPreferences

/**
 * Android [G6Prefs]: a private `SharedPreferences` file named [G6SessionStore.FILE_NAME].
 */
class G6PrefsAndroid(context: Context) : G6Prefs {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(G6SessionStore.FILE_NAME, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun getLong(key: String, defaultValue: Long): Long = prefs.getLong(key, defaultValue)

    override fun getInt(key: String, defaultValue: Int): Int = prefs.getInt(key, defaultValue)

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = prefs.getBoolean(key, defaultValue)

    override fun contains(key: String): Boolean = prefs.contains(key)

    override fun edit(block: G6Prefs.Editor.() -> Unit) {
        val editor = prefs.edit()
        AndroidEditor(editor).block()
        editor.apply()
    }

    private class AndroidEditor(private val editor: SharedPreferences.Editor) : G6Prefs.Editor {
        override fun putString(key: String, value: String?) {
            editor.putString(key, value)
        }

        override fun putLong(key: String, value: Long) {
            editor.putLong(key, value)
        }

        override fun putInt(key: String, value: Int) {
            editor.putInt(key, value)
        }

        override fun putBoolean(key: String, value: Boolean) {
            editor.putBoolean(key, value)
        }

        override fun remove(key: String) {
            editor.remove(key)
        }

        override fun clear() {
            editor.clear()
        }
    }
}
