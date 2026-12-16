package app.aaps.plugins.libre3.identity

import platform.Foundation.NSUserDefaults

/**
 * iOS [Libre3SensorPrefs], over `NSUserDefaults`.
 *
 * The file name of the Android side becomes a suite name here, so each sensor slot keeps its own
 * store exactly as it does on a phone. The data is app private on both platforms: a suite lives in
 * the app container, the same way a private `SharedPreferences` file lives in the app's data
 * directory.
 *
 * [editAndWait] writes the batch and then calls `synchronize`, and it returns that result. [edit]
 * writes the same batch and does not wait. That is the difference the driver leans on: the PIN and
 * the pairing key must really be stored before a connect starts.
 *
 * `NSUserDefaults` answers `0` or `false` for a missing key, so every number and boolean getter
 * asks `objectForKey` first. Without that, a missing wear time would read as zero and a missing
 * flag would read as false for a reason other than "nobody stored it".
 *
 * ## The PIN and the session keys stay in this suite as plain text
 *
 * `IosSecureEncrypt` in `:implementation` can encrypt a string with a key kept in the iOS Keychain.
 * This module does not call it. `:plugins:libre3` has no dependency graph of its own, and
 * `:implementation` is the app layer above the plugins. Depending on it from here would pull that
 * layer into the driver. Android stores `ble_pin`, `phase5_raw_key`, `k_enc` and `iv_enc` in a
 * private preferences file with no extra cipher. This suite is the same kind of store: app private,
 * not encrypted, and no safer than the app container.
 */
internal class Libre3SensorPrefsIos(suiteName: String) : Libre3SensorPrefs {

    /**
     * The slot's own suite.
     *
     * The name comes from [Libre3SensorStore.prefsFileName], or from the peripheral-id suite, so it
     * is never the bundle id and never the global domain. Those are the two names
     * `initWithSuiteName:` refuses.
     */
    private val defaults: NSUserDefaults = NSUserDefaults(suiteName = suiteName)

    override fun getString(key: String): String? = defaults.stringForKey(key)

    override fun getLong(key: String, defaultValue: Long): Long =
        if (defaults.objectForKey(key) == null) defaultValue else defaults.integerForKey(key)

    override fun getInt(key: String, defaultValue: Int): Int =
        if (defaults.objectForKey(key) == null) defaultValue else defaults.integerForKey(key).toInt()

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        if (defaults.objectForKey(key) == null) defaultValue else defaults.boolForKey(key)

    override fun editAndWait(block: Libre3SensorPrefs.Editor.() -> Unit): Boolean {
        apply(block)
        return defaults.synchronize()
    }

    override fun edit(block: Libre3SensorPrefs.Editor.() -> Unit) {
        apply(block)
    }

    /**
     * Every string in this suite.
     *
     * The peripheral-id store uses this to see an identifier another sensor address already holds.
     * A value that is not a string is skipped. `dictionaryRepresentation` can also list registration
     * defaults, so the caller has to compare the value it cares about and not treat every key as one
     * of ours.
     */
    internal fun stringEntries(): Map<String, String> {
        val out = linkedMapOf<String, String>()
        defaults.dictionaryRepresentation().keys.forEach { key ->
            val name = key as? String ?: return@forEach
            val value = defaults.stringForKey(name) ?: return@forEach
            out[name] = value
        }
        return out
    }

    private fun apply(block: Libre3SensorPrefs.Editor.() -> Unit) {
        val editor = IosEditor()
        editor.block()
        editor.applyTo(defaults)
    }

    /** Collects one edit block, then writes it in a single pass. */
    private class IosEditor : Libre3SensorPrefs.Editor {

        /** Changes in the order they were made. A null value means "remove this key". */
        private val changes = mutableListOf<Pair<String, Any?>>()

        private var clearFirst = false

        override fun putString(key: String, value: String?) {
            changes += key to value
        }

        override fun putInt(key: String, value: Int) {
            changes += key to value
        }

        override fun putLong(key: String, value: Long) {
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
                    null       -> defaults.removeObjectForKey(key)
                    is String  -> defaults.setObject(value, forKey = key)
                    is Long    -> defaults.setInteger(value, forKey = key)
                    is Int     -> defaults.setInteger(value.toLong(), forKey = key)
                    is Boolean -> defaults.setBool(value, forKey = key)
                    else       -> defaults.setObject(value.toString(), forKey = key)
                }
            }
        }
    }
}
