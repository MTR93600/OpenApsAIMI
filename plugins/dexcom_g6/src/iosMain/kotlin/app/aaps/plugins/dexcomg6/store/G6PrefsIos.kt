package app.aaps.plugins.dexcomg6.store

import platform.Foundation.NSUserDefaults

/**
 * iOS [G6Prefs], over a private `NSUserDefaults` suite.
 *
 * The suite name is [G6SessionStore.FILE_NAME], the same file name Android uses.
 * A missing key is not zero: `integerForKey` returns 0 for a missing key and for a stored 0,
 * so each getter checks `objectForKey` first.
 */
class G6PrefsIos : G6Prefs {

    private val defaults: NSUserDefaults = NSUserDefaults(suiteName = G6SessionStore.FILE_NAME)

    override fun getString(key: String): String? = defaults.stringForKey(key)

    override fun getLong(key: String, defaultValue: Long): Long =
        if (defaults.objectForKey(key) == null) defaultValue else defaults.integerForKey(key)

    override fun getInt(key: String, defaultValue: Int): Int =
        if (defaults.objectForKey(key) == null) defaultValue else defaults.integerForKey(key).toInt()

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        if (defaults.objectForKey(key) == null) defaultValue else defaults.boolForKey(key)

    override fun contains(key: String): Boolean = defaults.objectForKey(key) != null

    override fun edit(block: G6Prefs.Editor.() -> Unit) {
        val editor = IosEditor()
        editor.block()
        editor.applyTo(defaults)
    }

    private class IosEditor : G6Prefs.Editor {
        private val changes = mutableListOf<Pair<String, Any?>>()
        private var clearFirst = false

        override fun putString(key: String, value: String?) {
            changes += key to value
        }

        override fun putLong(key: String, value: Long) {
            changes += key to value
        }

        override fun putInt(key: String, value: Int) {
            changes += key to value
        }

        override fun putBoolean(key: String, value: Boolean) {
            changes += key to value
        }

        override fun remove(key: String) {
            changes += key to null
        }

        override fun clear() {
            clearFirst = true
            changes.clear()
        }

        fun applyTo(defaults: NSUserDefaults) {
            if (clearFirst) {
                defaults.dictionaryRepresentation().keys.forEach { key ->
                    (key as? String)?.let { defaults.removeObjectForKey(it) }
                }
            }
            changes.forEach { (key, value) ->
                when (value) {
                    null -> defaults.removeObjectForKey(key)
                    is String -> defaults.setObject(value, forKey = key)
                    is Long -> defaults.setInteger(value, forKey = key)
                    is Int -> defaults.setInteger(value.toLong(), forKey = key)
                    is Boolean -> defaults.setBool(value, forKey = key)
                    else -> defaults.setObject(value.toString(), forKey = key)
                }
            }
        }
    }
}
