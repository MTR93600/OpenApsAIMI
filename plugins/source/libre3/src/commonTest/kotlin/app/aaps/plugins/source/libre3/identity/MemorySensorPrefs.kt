package app.aaps.plugins.source.libre3.identity

/** The settings file of a sensor slot, in memory, for the tests. Kept over a new store, as the file is over an app restart. */
class MemorySensorPrefs : Libre3SensorPrefs {

    private val values = mutableMapOf<String, Any>()

    override fun getString(key: String): String? = values[key] as? String
    override fun getInt(key: String, defaultValue: Int): Int = values[key] as? Int ?: defaultValue
    override fun getLong(key: String, defaultValue: Long): Long = values[key] as? Long ?: defaultValue
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = values[key] as? Boolean ?: defaultValue

    override fun editAndWait(block: Libre3SensorPrefs.Editor.() -> Unit): Boolean {
        editor.block()
        return true
    }

    override fun edit(block: Libre3SensorPrefs.Editor.() -> Unit) {
        editor.block()
    }

    private val editor = object : Libre3SensorPrefs.Editor {
        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }

        override fun putInt(key: String, value: Int) {
            values[key] = value
        }

        override fun putLong(key: String, value: Long) {
            values[key] = value
        }

        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }

        override fun clear() {
            values.clear()
        }
    }
}
